package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/**
 * Item 199: "Get the Reddit App" opened reddit.onelink.me in a tab that stayed blank; the installed Reddit app never
 * opened. Cause (checked on Dec 16, 2026): reddit.onelink.me is an Android App Links host of com.reddit.frontpage
 * (its /.well-known/assetlinks.json), so in Chrome Android opens the link straight in the Reddit app. The server only
 * answers a real page load, and it answers with "301 market://details?id=com.reddit.frontpage" and an empty body,
 * so a WebView that loads it can at most reach the Play Store, never the app, and the tab is left blank.
 */
class Item199Test {
    private val own = "com.shekh.bddm"
    private val reddit = "https://reddit.onelink.me/MRHZ?deep_link_value=https%3A%2F%2Fwww.reddit.com%2Fr%2Fpics%2F&pid=xpromo"

    // ---- deep-link service hosts ----
    @Test fun redditOneLinkIsDeepLinkHost() = assertTrue(AppLinks.isDeepLinkHost(reddit))
    @Test fun otherProvidersAreDeepLinkHosts() {
        listOf(
            "https://example.onelink.me/abcd", "https://example.app.link/x", "https://example.test-app.link/x",
            "https://bnc.lt/x", "https://example.page.link/x", "https://app.adjust.com/abc", "https://abc.adj.st/x",
            "https://example.go.link/x", "https://example.sng.link/x", "HTTPS://Reddit.OneLink.ME/MRHZ",
            "http://reddit.onelink.me/MRHZ",
        ).forEach { assertTrue(it, AppLinks.isDeepLinkHost(it)) }
    }
    @Test fun normalSitesAreNotDeepLinkHosts() {
        listOf(
            "https://www.reddit.com/r/pics/", "https://www.youtube.com/watch?v=1", "https://onelink.me.evil.com/x",
            "https://evilonelink.me/x", "https://example.com/app.link", "https://example.com/?u=https://a.onelink.me/x",
            "https://app.link.evil.com/x", "intent://reddit.onelink.me/x#Intent;scheme=https;end", "reddit://x",
            "javascript:location='https://a.onelink.me'", "https://user@evil.com/a.onelink.me",
        ).forEach { assertFalse(it, AppLinks.isDeepLinkHost(it)) }
    }
    @Test fun userInfoAndPortDoNotFoolHost() {
        assertTrue(AppLinks.isDeepLinkHost("https://x@reddit.onelink.me:443/MRHZ"))
        assertFalse(AppLinks.isDeepLinkHost("https://reddit.onelink.me@evil.com/MRHZ"))
    }
    @Test fun webAppLinkRequiresNonBrowser() {
        val l = AppLinks.webAppLink(reddit)!!
        assertEquals(reddit, l.uri)
        assertTrue(l.requireNonBrowser)
        assertNull(l.pkg)
        assertNull(l.fallbackUrl)
        assertTrue(l.extras.isEmpty())
    }
    @Test fun webAppLinkOnlyForDeepLinkHosts() {
        assertNull(AppLinks.webAppLink("https://www.reddit.com/r/pics/"))
        assertNull(AppLinks.webAppLink("https://a.onelink.me/" + "x".repeat(9000)))
    }

    // ---- outcome of a deep-link hand-off ----
    @Test fun handOffLaunchesInstalledApp() {
        var started: AppLink? = null
        val r = AppLinks.open(AppLinks.webAppLink(reddit)!!, start = { started = it; true }, openMarket = { fail(); false })
        assertSame(AppLinkOutcome.Launched, r)
        assertEquals(reddit, started!!.uri)
    }
    @Test fun handOffWithoutAppKeepsLoadingThePage() {
        var market = false
        val r = AppLinks.open(AppLinks.webAppLink(reddit)!!, start = { false }, openMarket = { market = true; true })
        assertSame(AppLinkOutcome.Nothing, r)
        assertFalse("the page's own fallback (Play Store redirect) decides, not BDDM", market)
    }

    // ---- gesture rules (script hand-over shortly after a tap) ----
    @Test fun scriptHandOverRightAfterTapIsAllowed() {
        assertTrue(AppLinks.mayLaunch(hasGesture = false, isRedirect = false, isMainFrame = true, msSinceGesture = 300))
        assertTrue(AppLinks.mayLaunch(false, false, false, AppLinks.GESTURE_WINDOW_MS))
    }
    @Test fun scriptHandOverLongAfterTapIsBlocked() =
        assertFalse(AppLinks.mayLaunch(false, false, true, AppLinks.GESTURE_WINDOW_MS + 1))
    @Test fun noTapAtAllIsBlocked() {
        assertFalse(AppLinks.mayLaunch(false, false, true, -1))
        assertFalse(AppLinks.mayLaunch(false, false, true))
    }
    @Test fun item197RulesStillHold() {
        assertTrue(AppLinks.mayLaunch(true, false, false))
        assertTrue(AppLinks.mayLaunch(false, true, true))
        assertFalse(AppLinks.mayLaunch(false, true, false))
    }

    // ---- market:// (what the OneLink server redirects to when no app took the link) ----
    @Test fun marketLinkStillOpens() {
        val l = AppLinks.parse("market://details?id=com.reddit.frontpage&referrer=af_channel%3Dxpromo", own)!!
        assertEquals("market://details?id=com.reddit.frontpage&referrer=af_channel%3Dxpromo", l.uri)
        assertFalse(l.requireNonBrowser)
    }
    @Test fun customSchemeWithoutAppStaysOnPage() {
        val r = AppLinks.open(AppLinks.parse("reddit://reddit/r/pics", own)!!, start = { false }, openMarket = { fail(); false })
        assertSame(AppLinkOutcome.Nothing, r)
    }

    // ---- android-app:// ----
    @Test fun androidAppUriWithScheme() {
        val l = AppLinks.parse("android-app://com.reddit.frontpage/https/www.reddit.com/r/pics?x=1", own)!!
        assertEquals("https://www.reddit.com/r/pics?x=1", l.uri)
        assertEquals("com.reddit.frontpage", l.pkg)
        assertTrue(l.fromIntentUri)
    }
    @Test fun androidAppUriCustomScheme() =
        assertEquals("reddit://open/x", AppLinks.parse("android-app://com.reddit.frontpage/reddit/open/x", own)!!.uri)
    @Test fun androidAppUriPackageOnlyIsRejected() = assertNull(AppLinks.parse("android-app://com.reddit.frontpage", own))
    @Test fun androidAppUriUnsafeIsRejected() {
        assertNull(AppLinks.parse("android-app://com.reddit.frontpage/javascript/alert(1)", own))
        assertNull(AppLinks.parse("android-app://com.reddit.frontpage/file/sdcard/x", own))
        assertNull(AppLinks.parse("android-app://com.reddit.frontpage/content/x", own))
        assertNull(AppLinks.parse("android-app://com.reddit.frontpage/intent/x", own))
        assertNull(AppLinks.parse("android-app://com.shekh.bddm/https/example.com", own))
        assertNull(AppLinks.parse("android-app://not a package/https/x", own))
        assertNull(AppLinks.parse("android-app://", own))
        assertNull(AppLinks.parse("android-app://com.reddit.frontpage/https", own))
    }

    // ---- never launched ----
    @Test fun dangerousSchemesStillRejected() {
        listOf("javascript:alert(1)", "file:///sdcard/x", "content://x/y", "data:text/html,x", "about:blank")
            .forEach { assertNull(it, AppLinks.parse(it, own)) }
        assertNull(AppLinks.webAppLink("javascript:location='https://a.onelink.me/x'"))
    }
}
