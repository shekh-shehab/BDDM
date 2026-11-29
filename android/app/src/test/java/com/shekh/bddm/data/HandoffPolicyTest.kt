package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class HandoffPolicyTest {

    @Test
    fun shareTextExtractsUrl() {
        val p = HandoffPolicy.parse(
            action = HandoffPolicy.ACTION_SEND,
            dataString = null,
            extraText = "Watch this https://cdn.example.com/films/holiday.mp4 tonight",
            mime = "text/plain",
            extras = emptyMap(),
        )!!
        assertEquals("https://cdn.example.com/films/holiday.mp4", p.url)
        assertEquals("holiday.mp4", p.fileName)
        assertEquals(PendingDownload.Kind.Video, p.kind)
        assertEquals(0L, p.size)
    }

    @Test
    fun viewIntentUsesDataUrlAndDisposition() {
        val p = HandoffPolicy.parse(
            action = HandoffPolicy.ACTION_VIEW,
            dataString = "https://files.example.com/get?id=99",
            extraText = null,
            mime = "application/pdf",
            extras = mapOf(
                "Content-Disposition" to """attachment; filename="Report 2026.pdf"""",
                "Content-Length" to "2048000",
                "Referer" to "https://files.example.com/docs",
                "Cookie" to "sid=abc",
                "User-Agent" to "Vivaldi/7.0",
            ),
        )!!
        assertEquals("https://files.example.com/get?id=99", p.url)
        assertEquals("Report 2026.pdf", p.fileName)
        assertEquals(2_048_000L, p.size)
        assertEquals("https://files.example.com/docs", p.referer)
        assertEquals("sid=abc", p.headers["Cookie"])
        assertEquals("Vivaldi/7.0", p.headers["User-Agent"])
        assertEquals(PendingDownload.Kind.File, p.kind)
    }

    @Test
    fun filenameStarIsDecoded() {
        val name = HandoffPolicy.parseContentDisposition(
            "attachment; filename*=UTF-8''%E6%B8%AC%E8%A9%A6%20clip.mp4",
        )
        assertEquals("測試 clip.mp4", name)
    }

    @Test
    fun browserHeaderBlockIsMerged() {
        val h = HandoffPolicy.headersFromExtras(
            mapOf(
                "com.android.browser.headers" to "Cookie: a=1\nUser-Agent: Chrome/120\nReferer: https://news.example/",
                "origin" to "https://news.example",
            ),
        )
        assertEquals("a=1", h["Cookie"])
        assertEquals("Chrome/120", h["User-Agent"])
        assertEquals("https://news.example/", h["Referer"])
        assertEquals("https://news.example", h["Origin"])
    }

    @Test
    fun parseSizeAcceptsBytesAndUnits() {
        assertEquals(1024L, HandoffPolicy.parseSize("1024"))
        assertEquals(2_097_152L, HandoffPolicy.parseSize("2 MB"))
        assertEquals(0L, HandoffPolicy.parseSize(""))
        assertEquals(0L, HandoffPolicy.parseSize("unknown"))
    }

    @Test
    fun guessNameFallsBackToUrlThenMime() {
        assertEquals("setup.bin", HandoffPolicy.guessFileName("https://dl.example/setup.bin"))
        assertEquals("get.apk", HandoffPolicy.guessFileName("https://dl.example/get", mime = "application/vnd.android.package-archive"))
        assertEquals("download.pdf", HandoffPolicy.guessFileName("https://dl.example/", mime = "application/pdf"))
    }

    @Test
    fun confirmPopupForExternalFileViewButNotWebPages() {
        assertTrue(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/film.mp4",
                "video/mp4",
                isInternalLaunch = false,
            ),
        )
        assertTrue(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_DOWNLOAD,
                "https://cdn.example.com/ubuntu.iso",
                "application/octet-stream",
                isInternalLaunch = false,
            ),
        )
        assertTrue(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/archive.zip",
                null,
                isInternalLaunch = false,
            ),
        )
        assertFalse(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW,
                "https://example.com/article",
                "text/html",
                isInternalLaunch = false,
            ),
        )
        assertFalse(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW,
                "https://www.youtube.com/watch?v=abc",
                null,
                isInternalLaunch = false,
            ),
        )
        assertFalse(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/film.mp4",
                "video/mp4",
                isInternalLaunch = true,
            ),
        )
    }

    @Test
    fun shareActionIsAHandoff() {
        assertTrue(HandoffPolicy.isHandoffAction(HandoffPolicy.ACTION_SEND))
        assertFalse(HandoffPolicy.isHandoffAction("android.intent.action.MAIN"))
        val p = HandoffPolicy.parse(
            HandoffPolicy.ACTION_SEND,
            null,
            "https://www.youtube.com/watch?v=abc",
            "text/plain",
            emptyMap(),
        )!!
        assertEquals(PendingDownload.Kind.Video, p.kind)
        assertEquals("https://www.youtube.com/watch?v=abc", p.url)
    }

    @Test
    fun magnetAndEmptyAreRejected() {
        assertNull(
            HandoffPolicy.parse(HandoffPolicy.ACTION_VIEW, "magnet:?xt=urn:btih:abc", null, null, emptyMap()),
        )
        assertNull(
            HandoffPolicy.parse(HandoffPolicy.ACTION_SEND, null, "hello there", "text/plain", emptyMap()),
        )
    }
}
