package com.shekh.bddm.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Bug 153: anikoto plays its video in a megaplay.buzz frame and the video server (Cloudflare rule) only accepts
 * Referer "https://megaplay.buzz/". BDDM sent the anikoto page, got 403 on every playlist and segment, and kept
 * retrying. Verified by curl and yt-dlp against the live site (see GB-33): only that Referer returns 200.
 */
class Bug153Test {
    private val tab = "https://anikoto.cz/watch/fool-night-faef2/ep-1"
    private val frame = "https://megaplay.buzz/stream/s-2/190261/sub"
    private val stream = "https://fetch.nexabloom.top/anime/a/b/master.m3u8?t=sub&token=x"

    /** The live server's rule, as measured: 200 only for the player site's address. */
    private fun megaplay(@Suppress("UNUSED_PARAMETER") u: String, ref: String): Int = if (ref == "https://megaplay.buzz/") 200 else 403

    @Before fun reset() { MediaDetector.clear("t1"); BrowserAuth.cookieReader = { null } }

    // ---- 1. Referer order ----

    @Test
    fun choicesAreFrameSiteThenFrameAddressThenTab() {
        val c = Referers.choices(frame, tab)
        assertEquals(listOf("https://megaplay.buzz/", frame, tab), c.map { it.value })
        assertEquals(listOf(Referers.Kind.ORIGIN, Referers.Kind.FRAME, Referers.Kind.PAGE), c.map { it.kind })
    }

    @Test
    fun choicesDropFragmentsDuplicatesAndNonWebLinks() {
        assertEquals(listOf("https://p.test/", "https://p.test/x"), Referers.choices("https://p.test/x#top", "https://p.test/x").map { it.value })
        assertEquals(listOf(tab), Referers.choices("", tab).map { it.value })
        assertEquals(emptyList<String>(), Referers.choices("blob:abc", "about:blank").map { it.value })
    }

    @Test
    fun currentRefererIsAlwaysFirstSoWorkingSitesDoNotChange() {
        assertEquals(listOf(tab, "https://megaplay.buzz/", frame), Referers.candidates(tab, frame, tab))
        assertEquals(listOf("https://megaplay.buzz/", frame, tab), Referers.candidates("https://megaplay.buzz/", frame, tab))
        assertEquals(listOf(""), Referers.candidates("", "", ""))
        assertEquals(listOf(tab), Referers.candidates(tab, "", tab))
    }

    @Test
    fun rememberedKindGoesRightAfterTheCurrentOne() {
        assertEquals(listOf(tab, frame, "https://megaplay.buzz/"), Referers.candidates(tab, frame, tab, Referers.Kind.FRAME))
    }

    // ---- 3. probe: current first, only 401/403 falls back ----

    @Test
    fun anikotoPageIsRefusedSoPlayerSiteIsChosen() {
        val tried = ArrayList<String>()
        val r = Referers.resolve(stream, tab, frame, tab) { u, ref -> tried.add(ref); megaplay(u, ref) }
        assertEquals(Referers.Result.Chosen("https://megaplay.buzz/", Referers.Kind.ORIGIN), r)
        assertEquals(listOf(tab, "https://megaplay.buzz/"), tried)
    }

    @Test
    fun aRefererThatWorksIsKeptWithOneRequest() {
        var calls = 0
        val r = Referers.resolve(stream, "https://megaplay.buzz/", frame, tab) { u, ref -> calls++; megaplay(u, ref) }
        assertEquals(Referers.Result.Keep("https://megaplay.buzz/"), r)
        assertEquals(1, calls)
    }

    @Test
    fun otherAnswersThan401And403DoNotTryAnotherReferer() {
        for (code in listOf(404, 429, 500, 502, 503, -1)) {
            var calls = 0
            val r = Referers.resolve(stream, tab, frame, tab) { _, _ -> calls++; code }
            assertEquals("code $code", Referers.Result.Keep(tab), r)
            assertEquals("code $code", 1, calls)
        }
    }

    @Test
    fun a401AlsoMovesOn() {
        val r = Referers.resolve(stream, tab, frame, tab) { _, ref -> if (ref == frame) 206 else 401 }
        assertEquals(Referers.Result.Chosen(frame, Referers.Kind.FRAME), r)
    }

    @Test
    fun allRefusedIsReportedOnlyWhenThereWasSomethingElseToTry() {
        assertEquals(Referers.Result.AllRefused, Referers.resolve(stream, tab, frame, tab) { _, _ -> 403 })
        assertEquals(Referers.Result.Keep(tab), Referers.resolve(stream, tab, "", tab) { _, _ -> 403 })
    }

    @Test
    fun aSiteWithNoKnownFrameStaysOnTheTabPage() {
        var calls = 0
        val r = Referers.resolve("https://cdn.test/a.m3u8", "https://site.test/p", "", "https://site.test/p") { _, _ -> calls++; 200 }
        assertEquals(Referers.Result.Keep("https://site.test/p"), r)
        assertEquals(1, calls)
    }

    @Test
    fun serverMemoryKeepsTheKindThatWorked() {
        val m = Referers.Memory()
        assertNull(m.get("fetch.nexabloom.top"))
        m.remember("Fetch.Nexabloom.top", Referers.Kind.ORIGIN)
        assertEquals(Referers.Kind.ORIGIN, m.get("fetch.nexabloom.top"))
        m.remember("x.test", null)
        assertNull(m.get("x.test"))
    }

    // ---- 4. message ----

    @Test
    fun messageSaysTheSiteOnlyAllowsItsOwnPlayer() {
        assertTrue(Referers.ONLY_OWN_PLAYER.contains("only allows its own video player"))
        assertFalse(Referers.ONLY_OWN_PLAYER.contains("expired"))
    }

    // ---- 2. detector: the player frame becomes the Referer when the same stream is seen twice ----

    @Test
    fun hookFirstThenNetworkRefererReplacesTheTabPage() {
        // hook (JS xhr hint in the megaplay frame) arrives first: Referer = tab page
        MediaDetector.offer("t1", stream, tab, "File 185430 - MegaPlay", "xhr", frameUrl = frame, tabUrl = tab)
        assertEquals(tab, MediaDetector.forTab("t1").single().pageUrl)
        // then the network hit: the browser really sent the player site
        MediaDetector.offer("t1", stream, "https://megaplay.buzz/", "", "network", frameUrl = "https://megaplay.buzz/", tabUrl = tab)
        val m = MediaDetector.forTab("t1").single()
        assertEquals("https://megaplay.buzz/", m.pageUrl)
        assertEquals(frame, m.frameUrl)          // the first frame address is kept
        assertEquals(tab, m.tabUrl)
        assertEquals("File 185430 - MegaPlay", m.title)
    }

    @Test
    fun networkFirstThenHookKeepsTheRealReferer() {
        MediaDetector.offer("t1", stream, "https://megaplay.buzz/", "", "network", frameUrl = "https://megaplay.buzz/", tabUrl = tab)
        MediaDetector.offer("t1", stream, tab, "File 185430 - MegaPlay", "xhr", frameUrl = frame, tabUrl = tab)
        val m = MediaDetector.forTab("t1").single()
        assertEquals("https://megaplay.buzz/", m.pageUrl)
        assertEquals("https://megaplay.buzz/", m.frameUrl)
    }

    @Test
    fun aHintWithoutARealRefererNeverReplacesAnEarlierOne() {
        MediaDetector.offer("t1", "https://cdn.test/v.m3u8", "https://site.test/p", "", "network", tabUrl = "https://site.test/p")
        MediaDetector.offer("t1", "https://cdn.test/v.m3u8", "https://site.test/p", "", "xhr", tabUrl = "https://site.test/p")
        assertEquals("https://site.test/p", MediaDetector.forTab("t1").single().pageUrl)
    }

    @Test
    fun theFrameIsNotedForTheDownloadService() {
        MediaDetector.offer("t1", stream, tab, "", "xhr", frameUrl = frame, tabUrl = tab)
        assertEquals(frame, Referers.frameFor(stream))
        assertEquals(tab, Referers.pageFor(stream))
    }

    // ---- 5. real requests against a server with the megaplay rule + a playlist with disguised segment names ----

    private var server: ServerSocket? = null
    @After fun stop() { try { server?.close() } catch (_: Exception) {} }

    @Test
    fun liveHttpResolveFindsThePlayerSiteAndLeavesAWorkingRefererAlone() {
        val hits = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        server = s
        Thread {
            try {
                while (true) {
                    val c = s.accept()
                    c.use { sock ->
                        val lines = ArrayList<String>()
                        val r = sock.getInputStream().bufferedReader()
                        while (true) { val l = r.readLine() ?: break; if (l.isEmpty()) break; lines.add(l) }
                        val ref = lines.firstOrNull { it.startsWith("Referer:", true) }?.substringAfter(':')?.trim().orEmpty()
                        hits.add(ref)
                        val ok = ref == "https://player.test/"
                        val body = (if (ok) "#EXTM3U\n" else "<html>Attention Required! | Cloudflare</html>").toByteArray()
                        val head = "HTTP/1.1 ${if (ok) "200 OK" else "403 Forbidden"}\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                        sock.getOutputStream().apply { write(head.toByteArray()); write(body); flush() }
                    }
                }
            } catch (_: Exception) { }
        }.apply { isDaemon = true }.start()
        val url = "http://127.0.0.1:${s.localPort}/anime/master.m3u8?token=abc"
        val r = Referers.resolve(url, "https://anikoto.test/watch/1", "https://player.test/stream/1", "https://anikoto.test/watch/1", null, Referers::httpStatus)
        assertEquals(Referers.Result.Chosen("https://player.test/", Referers.Kind.ORIGIN), r)
        assertEquals(listOf("https://anikoto.test/watch/1", "https://player.test/"), hits)
        hits.clear()
        val r2 = Referers.resolve(url, "https://player.test/", "https://player.test/stream/1", "https://anikoto.test/watch/1", null, Referers::httpStatus)
        assertEquals(Referers.Result.Keep("https://player.test/"), r2)
        assertEquals(1, hits.size)
    }

    @Test
    fun disguisedSegmentNamesStayOutOfTheDetectedListAndTheDurationIsRead() {
        val text = javaClass.classLoader!!.getResourceAsStream("bug153-disguised.m3u8")!!.bufferedReader().readText()
        val segs = text.lines().filter { it.startsWith("http") }
        assertEquals(16, segs.size)
        assertEquals(setOf("jpg", "png", "webp", "ico", "html", "js", "css", "txt"), segs.map { it.substringAfterLast('.') }.toSet())
        // pieces named .jpg/.html/.js ... are video data; they must not be offered as downloads of their own
        for (u in segs) assertNull(u, MediaClassifier.classify(u))
        assertFalse(HlsParser.isMaster(text))
        val expected = text.lines().filter { it.startsWith("#EXTINF:") }.sumOf { it.substringAfter(':').substringBefore(',').toDouble() }
        assertEquals(expected, HlsParser.mediaDuration(text), 0.01)
        // saving the playlist for the downloader keeps every piece address as it is
        val saved = HlsParser.absolutize(text, "https://fetch.nexabloom.top/anime/a/b/index-f2.m3u8")
        assertEquals(segs, saved.lines().filter { it.startsWith("http") })
    }
}
