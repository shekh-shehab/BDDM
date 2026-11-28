package com.shekh.bddm.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class BrowserAuthTest {
    @Before
    fun setup() {
        BrowserAuth.cookieReader = { url ->
            when {
                url.contains("cdn.example.com") -> "media=1; shared=cdn"
                url.contains("example.com") -> "cf_clearance=abc; session=page"
                else -> null
            }
        }
    }

    @After
    fun tearDown() {
        BrowserAuth.cookieReader = { null }
        BrowserAuth.userAgent = ""
    }

    @Test
    fun originFromPageUrl() {
        assertEquals("https://watch.example.com", BrowserAuth.originOf("https://watch.example.com/ep/12?x=1"))
        assertEquals("https://watch.example.com:8443", BrowserAuth.originOf("https://watch.example.com:8443/a"))
        assertEquals("", BrowserAuth.originOf("about:blank"))
    }

    @Test
    fun cookieHeaderMergesPageAndMediaHosts() {
        val h = BrowserAuth.cookieHeader("https://cdn.example.com/master.m3u8", "https://example.com/watch/1")
        assertTrue(h.contains("cf_clearance=abc"))
        assertTrue(h.contains("session=page"))
        assertTrue(h.contains("media=1"))
    }

    @Test
    fun netscapeFileHasHostAndParentDomain() {
        val lines = BrowserAuth.netscapeLines("www.example.com", "cf_clearance=tok")
        assertTrue(lines.any { it.startsWith("www.example.com\tFALSE\t/\tTRUE\t") && it.endsWith("cf_clearance\ttok") })
        assertTrue(lines.any { it.startsWith(".example.com\tTRUE\t/\tTRUE\t") && it.endsWith("cf_clearance\ttok") })
    }

    @Test
    fun codeTitlesAreReplacedByThePageTitle() {
        assertTrue(BrowserAuth.looksLikeCodeTitle("zqlmmzlmztvjzqh1"))
        assertTrue(BrowserAuth.looksLikeCodeTitle("LxmqfrXSCkZped7"))
        assertFalse(BrowserAuth.looksLikeCodeTitle("Black Clover Episode 12"))
        assertEquals(
            "Black Clover Episode 12",
            BrowserAuth.readableTitle("zqlmmzlmztvjzqh1", "Black Clover Episode 12", "https://cdn.example.com/zqlmmzlmztvjzqh1/master.m3u8"),
        )
    }

    @Test
    fun embedIsDroppedWhenARealStreamWasCaptured() {
        val embed = DetectedMedia("https://oppainet.net/embed/LxmqfrXSCkZped7", MediaKind.EMBED, "LxmqfrXSCkZped7", "https://oppainet.net/watch/1", "iframe")
        val hls = DetectedMedia("https://cdn.example.com/zqlmmzlmztvjzqh1/master.m3u8", MediaKind.HLS, "zqlmmzlmztvjzqh1", "https://oppainet.net/watch/1", "network")
        val out = BrowserAuth.preferCapturedStreams(listOf(embed, hls))
        assertEquals(1, out.size)
        assertEquals(MediaKind.HLS, out[0].kind)
        assertEquals("https://cdn.example.com/zqlmmzlmztvjzqh1/master.m3u8", out[0].url)
        assertEquals(
            hls,
            BrowserAuth.preferredStream(listOf(embed, hls), embed.url),
        )
    }

    @Test
    fun pageFallbackStaysWhenNoStreamWasCaptured() {
        val page = DetectedMedia("https://youtube.com/watch?v=abc", MediaKind.PAGE, "A YouTube video", "https://youtube.com/watch?v=abc", "page")
        val out = BrowserAuth.preferCapturedStreams(listOf(page))
        assertEquals(1, out.size)
        assertEquals(MediaKind.PAGE, out[0].kind)
    }

    @Test
    fun playlistBodyDetection() {
        assertTrue(BrowserAuth.isPlaylistBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n1.m3u8\n"))
        assertFalse(BrowserAuth.isPlaylistBody("<!DOCTYPE html><html>Just a moment...</html>"))
        assertTrue(BrowserAuth.looksBlockedOrExpired("<html>cloudflare</html>", 200))
        assertTrue(BrowserAuth.looksBlockedOrExpired("nope", 403))
        assertFalse(BrowserAuth.looksBlockedOrExpired("#EXTM3U\n#EXTINF:1,\na.ts\n", 200))
    }

    @Test
    fun completeHeadersIncludeUaRefererOriginAndCookies() {
        BrowserAuth.userAgent = "TestUA/1.0"
        val h = BrowserAuth.headers("https://cdn.example.com/master.m3u8", "https://example.com/watch/1")
        assertEquals("TestUA/1.0", h["User-Agent"])
        assertEquals("https://example.com/watch/1", h["Referer"])
        assertEquals("https://example.com", h["Origin"])
        assertTrue(h["Cookie"]!!.contains("cf_clearance=abc"))
    }
}
