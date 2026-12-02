package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Item 150: BDDM as the phone's default browser. */
class DefaultBrowserTest {
    private val view = HandoffPolicy.ACTION_VIEW
    private val browsable = setOf("android.intent.category.BROWSABLE", "android.intent.category.DEFAULT")

    private fun route(url: String, mime: String? = null, extras: Map<String, String> = emptyMap(), extraText: String? = null) =
        HandoffPolicy.route(view, url, mime, extras = extras, categories = browsable, scheme = url.substringBefore(':'), extraText = extraText)

    // ---- ordinary links open in the browser ----
    @Test fun ordinaryWebLinksOpenInTheBrowser() {
        for (u in listOf(
            "https://example.com/",
            "https://example.com/article/123?utm=x",
            "http://news.site/a/b.html",
            "https://www.youtube.com/watch?v=abc",
            "https://m.facebook.com/story.php?id=1",
            "https://l.messenger.com/l.php?u=https%3A%2F%2Fexample.com&h=abc",
            "https://chat.whatsapp.com/Invite123",
        )) {
            assertEquals(u, HandoffPolicy.Route.Browser, route(u))
            assertTrue(u, HandoffPolicy.isBrowserLinkOpen(view, u, null, emptyMap(), "https"))
        }
        assertEquals(HandoffPolicy.Route.Browser, route("https://example.com/", mime = "text/html"))
    }

    @Test fun browserStyleExtrasDoNotTurnALinkIntoADownload() {
        // What other apps add when they open a link: referrer / app id / Custom Tabs bits.
        val extras = mapOf(
            "com.android.browser.application_id" to "com.facebook.orca",
            "android.support.customtabs.extra.SESSION" to "x",
            "create_new_tab" to "true",
        )
        assertEquals(HandoffPolicy.Route.Browser, route("https://example.com/post", extras = extras))
    }

    // ---- files and media still go to the popup ----
    @Test fun fileAndMediaLinksStillGoToThePopup() {
        for (ext in listOf("mp4", "mkv", "apk", "zip", "pdf", "m3u8", "mp3", "webm", "mpd", "rar", "7z", "iso", "exe")) {
            val u = "https://cdn.example.com/files/name.$ext"
            assertEquals(u, HandoffPolicy.Route.Popup, route(u))
            assertEquals(u, HandoffPolicy.Route.Popup, route("$u?token=abc"))
            assertFalse(u, HandoffPolicy.isBrowserLinkOpen(view, u, null, emptyMap(), "https"))
        }
        assertEquals(HandoffPolicy.Route.Popup, route("https://example.com/get", mime = "video/mp4"))
        assertEquals(HandoffPolicy.Route.Popup, route("https://example.com/get", mime = "application/pdf"))
    }

    // ---- bug 138: Vivaldi / Kiwi external download manager handoff ----
    @Test fun vivaldiHandoffWithFilenameExtrasStillGoesToThePopup() {
        val url = "https://fr2.anon-viewer.com/get?id=Lxmq&token=abc" // no extension, no MIME
        val extras = mapOf(
            "android.intent.extra.TEXT" to url,
            "com.android.extra.filename" to "anonyviewer.com_Instagram_pree.mp4",
            "filename" to "anonyviewer.com_Instagram_pree.mp4",
            "title" to "anonyviewer.com_Instagram_pree.mp4",
        )
        assertEquals(HandoffPolicy.Route.Popup, route(url, extras = extras, extraText = url))
        assertTrue(HandoffPolicy.isExplicitComponentHandoff(view, url, extras = extras, extraText = url))
        assertFalse(HandoffPolicy.isBrowserLinkOpen(view, url, null, extras, "https", url))
    }

    @Test fun filenameExtrasAloneAreEnoughForThePopup() {
        val url = "https://host.example.com/dl?id=9"
        for (key in listOf("com.android.extra.filename", "filename", "Content-Disposition", "content-length")) {
            val v = if (key == "content-length") "12345" else "x.bin"
            assertEquals(key, HandoffPolicy.Route.Popup, route(url, extras = mapOf(key to v)))
        }
    }

    @Test fun vivaldiHandoffWithoutFilenameExtrasStillGoesToThePopupBecauseOfExtraText() {
        val url = "https://fr2.anon-viewer.com/get?id=Lxmq&token=abc"
        assertEquals(HandoffPolicy.Route.Popup, route(url, extraText = url))
        assertEquals(HandoffPolicy.Route.Popup, route(url, extras = mapOf("android.intent.extra.TEXT" to url)))
        assertTrue(HandoffPolicy.hasDownloaderMarkers(url))
        assertFalse(HandoffPolicy.hasDownloaderMarkers(null))
        assertFalse(HandoffPolicy.hasDownloaderMarkers("   "))
    }

    @Test fun otherHandoffActionsAreUnchanged() {
        val u = "https://cdn.example.com/page-without-extension"
        assertEquals(HandoffPolicy.Route.Popup, HandoffPolicy.route(HandoffPolicy.ACTION_SEND, null, "text/plain", extraText = u))
        assertEquals(HandoffPolicy.Route.Popup, HandoffPolicy.route(HandoffPolicy.ACTION_DOWNLOAD, u, null))
        assertEquals(HandoffPolicy.Route.Popup, HandoffPolicy.route(view, "content://x/y", null, scheme = "content"))
        assertEquals(HandoffPolicy.Route.None, HandoffPolicy.route(view, "magnet:?xt=urn:btih:abc", null, scheme = "magnet"))
        assertFalse(HandoffPolicy.isBrowserLinkOpen(HandoffPolicy.ACTION_SEND, u, null, emptyMap(), "https"))
        assertFalse(HandoffPolicy.isBrowserLinkOpen(view, "ftp://x/y", null, emptyMap(), "ftp"))
    }

    // ---- Settings button ----
    @Test fun settingsButtonPlan() {
        assertEquals(DefaultBrowserPolicy.Step.RequestRole, DefaultBrowserPolicy.plan(34, roleAvailable = true, isDefault = false))
        assertEquals(DefaultBrowserPolicy.Step.RequestRole, DefaultBrowserPolicy.plan(29, roleAvailable = true, isDefault = false))
        assertEquals(DefaultBrowserPolicy.Step.OpenDefaultAppsSettings, DefaultBrowserPolicy.plan(28, roleAvailable = false, isDefault = false))
        assertEquals(DefaultBrowserPolicy.Step.OpenDefaultAppsSettings, DefaultBrowserPolicy.plan(34, roleAvailable = false, isDefault = false))
        assertEquals(DefaultBrowserPolicy.Step.OpenDefaultAppsSettings, DefaultBrowserPolicy.plan(26, roleAvailable = true, isDefault = false))
        assertEquals(DefaultBrowserPolicy.Step.AlreadyDefault, DefaultBrowserPolicy.plan(34, roleAvailable = true, isDefault = true))
        assertEquals("Set as default browser", DefaultBrowserPolicy.buttonText(false))
        assertEquals("Default apps settings", DefaultBrowserPolicy.buttonText(true))
        assertTrue(DefaultBrowserPolicy.statusText(true).startsWith("BDDM is your default browser"))
        assertFalse(DefaultBrowserPolicy.statusText(false).startsWith("BDDM is your default browser"))
    }

    // ---- manifest: what Android's default-browser chooser requires ----
    @Test fun manifestHasTheBrowserEntryAndNothingElseTakesHttpLinks() {
        val text = manifest()
        val share = activity(text, ".ShareActivity")
        val filters = Regex("<intent-filter[\\s\\S]*?</intent-filter>").findAll(share).map { it.value }.toList()
        val web = filters.filter { it.contains("android:scheme=\"http\"") }
        val webView = web.first { it.contains("android.intent.action.VIEW") }
        // The chooser looks for VIEW + DEFAULT + BROWSABLE with http AND https and no MIME type or host restriction.
        assertTrue(webView.contains("android.intent.category.DEFAULT"))
        assertTrue(webView.contains("android.intent.category.BROWSABLE"))
        assertTrue(webView.contains("android:scheme=\"https\""))
        assertFalse(webView.contains("mimeType"))
        assertFalse(webView.contains("android:host"))
        assertFalse(webView.contains("android:path"))
        assertFalse("DOWNLOAD lives in its own filter", webView.contains("android.intent.action.DOWNLOAD"))
        // Download-manager entry is kept (item 138).
        assertTrue(web.any { it.contains("android.intent.action.DOWNLOAD") && it.contains("android:scheme=\"https\"") })
        // No other activity takes http(s) links, or the chooser would split in two (item 138).
        val others = listOf(".MainActivity", ".browser.BrowserActivity", ".LaunchActivity").map { activity(text, it) }
        others.forEach { assertFalse(it.contains("android:scheme=\"http\"")) }
        // The browser itself keeps its APP_BROWSER entry; the launcher is still LaunchActivity (items 119 / 149).
        val browser = activity(text, ".browser.BrowserActivity")
        assertTrue(browser.contains("android.intent.category.APP_BROWSER"))
        assertTrue(activity(text, ".LaunchActivity").contains("android.intent.category.LAUNCHER"))
    }

    private fun manifest(): String =
        listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"), File("android/app/src/main/AndroidManifest.xml"))
            .first { it.isFile }.readText()

    private fun activity(manifest: String, name: String): String {
        val start = manifest.indexOf("android:name=\"$name\"")
        assertTrue("missing $name", start >= 0)
        return manifest.substring(manifest.lastIndexOf("<activity", start), manifest.indexOf("</activity>", start))
    }
}
