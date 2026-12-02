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

    @Test
    fun vivaldiViewOfFileWithoutMimeGoesToPopup() {
        // External download managers often send ACTION_VIEW with no MIME type.
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/ubuntu.iso",
                mime = null,
                isInternalLaunch = false,
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/holiday.mp4?token=abc",
                mime = null,
            ),
        )
    }

    @Test
    fun vivaldiOrFirefoxTokenUrlWithLengthIsADownload() {
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/get?id=99&token=x",
                mime = null,
                extras = mapOf("Content-Length" to "8192000", "Content-Disposition" to "attachment; filename=clip.mp4"),
            ),
        )
    }

    @Test
    fun firefoxShareTextPlainGoesToPopup() {
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_SEND,
                url = null,
                mime = "text/plain",
                extraText = "https://cdn.example.com/film.mp4",
            ),
        )
        // Sharing a site page is also a download request, not "open in the browser".
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_SEND,
                url = null,
                mime = "text/plain",
                extraText = "Watch https://www.youtube.com/watch?v=abc",
            ),
        )
    }

    @Test
    fun fileAndContentViewGoToPopup() {
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                url = "content://media/external/file/1",
                mime = "video/mp4",
                scheme = "content",
                extras = mapOf("url" to "https://cdn.example.com/film.mp4"),
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                url = "file:///storage/emulated/0/Download/setup.bin",
                mime = "application/octet-stream",
                scheme = "file",
            ),
        )
    }

    @Test
    fun explicitBrowseOfAPageGoesToBrowserNotPopup() {
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://example.com/article",
                mime = "text/html",
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://www.youtube.com/watch?v=abc",
                mime = null,
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(
                action = "android.intent.action.WEB_SEARCH",
                url = "kotlin coroutines",
                mime = null,
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(
                action = "android.intent.action.MAIN",
                url = null,
                mime = null,
                categories = setOf("android.intent.category.APP_BROWSER"),
            ),
        )
    }

    @Test
    fun internalLaunchNeverStealsToPopup() {
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(
                HandoffPolicy.ACTION_VIEW,
                "https://cdn.example.com/film.mp4",
                mime = "video/mp4",
                isInternalLaunch = true,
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
    fun launcherIntentIsIgnoredByHandoff() {
        assertEquals(
            HandoffPolicy.Route.None,
            HandoffPolicy.route(
                action = "android.intent.action.MAIN",
                url = null,
                mime = null,
                categories = setOf("android.intent.category.LAUNCHER"),
            ),
        )
        assertTrue(
            HandoffPolicy.isPlainLauncherTap(
                action = "android.intent.action.MAIN",
                categories = setOf("android.intent.category.LAUNCHER"),
            ),
        )
    }

    @Test
    fun vivaldiExplicitLauncherComponentWithUrlGoesToPopup() {
        // Kiwi/Vivaldi: Intent.ACTION_VIEW, setClassName(package, saved activity),
        // extras TEXT + com.android.extra.filename. The saved activity is often MainActivity.
        val extras = mapOf(
            "android.intent.extra.TEXT" to "https://cdn.example.com/holiday.mp4",
            "com.android.extra.filename" to "holiday.mp4",
            "filename" to "holiday.mp4",
            "title" to "holiday.mp4",
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                action = HandoffPolicy.ACTION_VIEW,
                url = "https://cdn.example.com/holiday.mp4",
                mime = null,
                extras = extras,
                extraText = "https://cdn.example.com/holiday.mp4",
            ),
        )
        val parsed = HandoffPolicy.parse(
            HandoffPolicy.ACTION_VIEW,
            "https://cdn.example.com/holiday.mp4",
            "https://cdn.example.com/holiday.mp4",
            null,
            extras,
        )!!
        assertEquals("holiday.mp4", parsed.fileName)
    }

    @Test
    fun launchIntentForPackagePlusUrlGoesToPopup() {
        // getLaunchIntentForPackage() is ACTION_MAIN + LAUNCHER; some browsers then setData/EXTRA_TEXT.
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                action = "android.intent.action.MAIN",
                url = "https://cdn.example.com/setup.bin",
                mime = null,
                extraText = "https://cdn.example.com/setup.bin",
                categories = setOf("android.intent.category.LAUNCHER"),
            ),
        )
        assertFalse(
            HandoffPolicy.isPlainLauncherTap(
                action = "android.intent.action.MAIN",
                url = "https://cdn.example.com/setup.bin",
                extraText = "https://cdn.example.com/setup.bin",
                categories = setOf("android.intent.category.LAUNCHER"),
            ),
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                action = "android.intent.action.MAIN",
                url = null,
                mime = null,
                extraText = "https://files.example.com/report.pdf",
                categories = setOf("android.intent.category.LAUNCHER"),
            ),
        )
    }

    @Test
    fun firefoxPackageTargetedViewOfAFileGoesToPopup() {
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                action = HandoffPolicy.ACTION_VIEW,
                url = "https://cdn.example.com/book.pdf",
                mime = "application/pdf",
            ),
        )
    }

    @Test
    fun vivaldiAnonViewerCdnUrlWithFilenameExtrasIsAPopup() {
        // Real 1.6.9 failure: https://fr2.anon-viewer.com/... has no file
        // extension and no MIME. Vivaldi/Kiwi still send the URL as data and
        // EXTRA_TEXT, plus com.android.extra.filename / filename / title.
        // route() used to return Browser, so BrowserActivity loaded the mp4
        // as a page and the in-app confirm sheet appeared on top.
        val url = "https://fr2.anon-viewer.com/get?id=Lxmq&token=abc"
        val extras = mapOf(
            "android.intent.extra.TEXT" to url,
            "com.android.extra.filename" to "anonyviewer.com_Instagram_pree.mp4",
            "filename" to "anonyviewer.com_Instagram_pree.mp4",
            "title" to "anonyviewer.com_Instagram_pree.mp4",
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(
                action = HandoffPolicy.ACTION_VIEW,
                url = url,
                mime = null,
                extras = extras,
                extraText = url,
            ),
        )
        assertTrue(
            HandoffPolicy.shouldConfirmFromBrowser(
                HandoffPolicy.ACTION_VIEW, url, null, isInternalLaunch = false,
                extras = extras, extraText = url,
            ),
        )
        assertTrue(
            HandoffPolicy.isExplicitComponentHandoff(
                HandoffPolicy.ACTION_VIEW, url, mime = null,
                extras = extras, extraText = url,
            ),
        )
        assertFalse(
            HandoffPolicy.isExplicitComponentHandoff(
                HandoffPolicy.ACTION_VIEW, url, mime = null,
                isInternalLaunch = true, extras = extras, extraText = url,
            ),
        )
        val parsed = HandoffPolicy.parse(HandoffPolicy.ACTION_VIEW, url, url, null, extras)!!
        assertEquals("anonyviewer.com_Instagram_pree.mp4", parsed.fileName)
    }

    @Test
    fun explicitViewOfExtensionlessUrlOnBrowserOrMainIsStillAHandoff() {
        // Even if Vivaldi omits the filename extras, an explicit ACTION_VIEW
        // of a URL at MainActivity/BrowserActivity (no implicit VIEW filter)
        // is a download-manager handoff, not "open this page in the browser".
        val url = "https://fr2.anon-viewer.com/get?id=Lxmq&token=abc"
        assertTrue(
            HandoffPolicy.isExplicitComponentHandoff(
                HandoffPolicy.ACTION_VIEW, url, mime = null, extraText = url,
            ),
        )
        // Item 150: ShareActivity is also the default-browser target. A bare page URL (data only, no
        // EXTRA_TEXT) still means "open in the BDDM browser", but a download manager's VIEW repeats the
        // link in EXTRA_TEXT, so that stays a popup even without a file extension or filename extras.
        assertEquals(
            HandoffPolicy.Route.Browser,
            HandoffPolicy.route(HandoffPolicy.ACTION_VIEW, url, mime = null),
        )
        assertEquals(
            HandoffPolicy.Route.Popup,
            HandoffPolicy.route(HandoffPolicy.ACTION_VIEW, url, mime = null, extraText = url),
        )
    }
}
