package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/**
 * Item 197: "Open in app" links in the browser opened the Play Store even though the app was installed.
 * Cause: shouldOverrideUrlLoading returned true for every non-http link without starting anything, so pages
 * (intent://, instagram://, tg:// ...) saw no app launch and fell back to their Play Store link.
 */
class Item197Test {
    private val own = "com.shekh.bddm"
    private fun parse(u: String) = AppLinks.parse(u, own)

    private val insta = "intent://instagram.com/_u/someone#Intent;package=com.instagram.android;scheme=https;end"
    private val withFallback =
        "intent://open?id=5#Intent;scheme=myapp;package=com.example.app;S.browser_fallback_url=https%3A%2F%2Fexample.com%2Fdownload%3Fa%3D1%26b%3D2;end"

    // ---- intent:// parsing ----
    @Test fun intentUriBecomesSchemeUri() {
        val l = parse("intent://open?id=5#Intent;scheme=myapp;package=com.example.app;end")!!
        assertEquals("myapp://open?id=5", l.uri)
        assertEquals("com.example.app", l.pkg)
        assertEquals(AppLinks.ACTION_VIEW, l.action)
        assertTrue(l.fromIntentUri)
    }
    @Test fun httpsSchemeWithPackageIsAllowed() {
        val l = parse(insta)!!
        assertEquals("https://instagram.com/_u/someone", l.uri)
        assertEquals("com.instagram.android", l.pkg)
    }
    @Test fun httpsSchemeWithoutPackageIsRejected() = assertNull(parse("intent://example.com/x#Intent;scheme=https;end"))
    @Test fun missingSchemeIsRejected() = assertNull(parse("intent://open?id=5#Intent;package=com.example.app;end"))
    @Test fun missingIntentMarkerIsRejected() = assertNull(parse("intent://open?id=5"))
    @Test fun schemeIsLowercased() = assertEquals("myapp://x", parse("intent://x#Intent;scheme=MyApp;package=com.a.b;end")!!.uri)
    @Test fun packageOnlyIntentIsAllowed() {
        val l = parse("intent:#Intent;package=com.example.app;end")!!
        assertNull(l.uri)
        assertEquals("com.example.app", l.pkg)
    }
    @Test fun noDataAndNoPackageIsRejected() = assertNull(parse("intent:#Intent;action=android.intent.action.VIEW;end"))
    @Test fun customActionIsKept() = assertEquals("com.example.OPEN", parse("intent://x#Intent;scheme=a;package=com.a.b;action=com.example.OPEN;end")!!.action)
    @Test fun explicitViewActionIsKept() = assertEquals(AppLinks.ACTION_VIEW, parse("intent://x#Intent;scheme=a;package=com.a.b;action=android.intent.action.VIEW;end")!!.action)
    @Test fun otherSystemActionsAreRejected() {
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;action=android.intent.action.CALL;end"))
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;action=android.intent.action.DELETE;end"))
    }

    // ---- sanitising ----
    @Test fun componentIsDropped() {
        val l = parse("intent://x#Intent;scheme=a;package=com.a.b;component=com.shekh.bddm/.MainActivity;end")!!
        assertEquals("com.a.b", l.pkg)
        assertFalse(l.toString().contains("MainActivity"))
    }
    @Test fun componentOnlyLinkWithoutPackageIsRejected() =
        assertNull(parse("intent:#Intent;component=com.shekh.bddm/.MainActivity;end"))
    @Test fun selectorIsDroppedWithEverythingAfterIt() {
        val l = parse("intent://x#Intent;scheme=a;package=com.a.b;SEL;scheme=evil;package=com.evil;end")!!
        assertEquals("a://x", l.uri)
        assertEquals("com.a.b", l.pkg)
    }
    @Test fun ownPackageIsRejected() = assertNull(parse("intent://x#Intent;scheme=a;package=$own;end"))
    @Test fun badPackageNamesAreRejected() {
        assertNull(parse("intent://x#Intent;scheme=a;package=nodots;end"))
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a%2Fb;end"))
        assertNull(parse("intent://x#Intent;scheme=a;package=;end"))
    }
    @Test fun dangerousDataSchemesInsideIntentAreRejected() {
        for (s in listOf("javascript", "file", "content", "data", "intent", "blob", "about")) {
            assertNull(s, parse("intent://x#Intent;scheme=$s;package=com.a.b;end"))
        }
    }
    @Test fun onlyStringExtrasAreKept() {
        val l = parse("intent://x#Intent;scheme=a;package=com.a.b;S.token=abc%20d;i.count=5;B.flag=true;launchFlags=0x10000000;end")!!
        assertEquals(mapOf("token" to "abc d"), l.extras)
    }
    @Test fun fallbackUrlIsNotAnExtra() = assertTrue(parse(withFallback)!!.extras.isEmpty())
    @Test fun categoriesInTheLinkAreIgnored() {
        val l = parse("intent://x#Intent;scheme=a;package=com.a.b;category=android.intent.category.LAUNCHER;end")!!
        assertEquals("a://x", l.uri)
    }

    // ---- fallback url ----
    @Test fun fallbackUrlIsDecoded() = assertEquals("https://example.com/download?a=1&b=2", parse(withFallback)!!.fallbackUrl)
    @Test fun nonWebFallbackUrlIsIgnored() {
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;S.browser_fallback_url=javascript%3Aalert(1);end")!!.fallbackUrl)
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;S.browser_fallback_url=intent%3A%2F%2Fy%23Intent%3Bend;end")!!.fallbackUrl)
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;S.browser_fallback_url=file%3A%2F%2F%2Fsdcard;end")!!.fallbackUrl)
    }
    @Test fun plusInFallbackIsKept() = assertEquals("https://e.com/a+b", parse("intent://x#Intent;scheme=a;package=com.a.b;S.browser_fallback_url=https%3A%2F%2Fe.com%2Fa+b;end")!!.fallbackUrl)

    // ---- custom schemes ----
    @Test fun customSchemesAreLaunched() {
        for (u in listOf("instagram://user?username=x", "fb://profile/123", "tg://resolve?domain=abc", "whatsapp://send?text=hi",
            "vnd.youtube://watch?v=abc", "vnd.youtube:abc", "tel:+8801700000000", "mailto:a@b.com", "sms:123", "geo:0,0?q=dhaka",
            "market://details?id=com.example.app", "twitter://user?screen_name=x", "snssdk1128://x")) {
            val l = parse(u)
            assertNotNull(u, l)
            assertEquals(u, l!!.uri)
            assertEquals(AppLinks.ACTION_VIEW, l.action)
            assertNull(l.pkg)
            assertFalse(l.fromIntentUri)
        }
    }
    @Test fun uppercaseCustomSchemeStillWorks() = assertNotNull(parse("TG://resolve?domain=abc"))
    @Test fun dangerousSchemesAreNeverLaunched() {
        for (u in listOf("javascript:alert(1)", "file:///sdcard/a.apk", "content://media/external/1", "data:text/html,hi", "blob:https://x/1",
            "about:blank", "vbscript:x", "view-source:https://x", "ftp://x/y", "magnet:?xt=urn:btih:abc", "bddm://x", "android-app://com.a.b",
            "JAVASCRIPT:alert(1)", "  javascript:alert(1)")) {
            assertNull(u, parse(u))
        }
    }
    @Test fun garbageIsRejected() {
        assertNull(parse(""))
        assertNull(parse("not a url"))
        assertNull(parse("://x"))
        assertNull(parse("1abc://x"))
        assertNull(parse("a".repeat(9000) + "://x"))
        assertNull(parse("intent://x#Intent;scheme=a;package=com.a.b;S.k=" + "v".repeat(9000) + ";end"))
    }

    // ---- normal browsing is not touched ----
    @Test fun httpAndHttpsAreNotAppLinks() {
        assertNull(parse("https://example.com/a"))
        assertNull(parse("http://example.com/a"))
        assertNull(parse("HTTPS://example.com/a"))
        assertTrue(AppLinks.isWeb("https://x.com"))
        assertTrue(AppLinks.isWeb("HTTP://x.com"))
        assertFalse(AppLinks.isWeb("instagram://x"))
        assertFalse(AppLinks.isWeb("intent://x#Intent;end"))
    }

    // ---- gesture gate (ad popups / auto redirects must not launch apps) ----
    @Test fun tapLaunches() = assertTrue(AppLinks.mayLaunch(hasGesture = true, isRedirect = false, isMainFrame = true))
    @Test fun tapInFrameLaunches() = assertTrue(AppLinks.mayLaunch(hasGesture = true, isRedirect = false, isMainFrame = false))
    @Test fun redirectAfterTapLaunches() = assertTrue(AppLinks.mayLaunch(hasGesture = false, isRedirect = true, isMainFrame = true))
    @Test fun scriptWithoutTapDoesNotLaunch() = assertFalse(AppLinks.mayLaunch(hasGesture = false, isRedirect = false, isMainFrame = true))
    @Test fun frameRedirectWithoutTapDoesNotLaunch() = assertFalse(AppLinks.mayLaunch(hasGesture = false, isRedirect = true, isMainFrame = false))

    // ---- Play Store only after the app is really missing ----
    private fun run(link: AppLink, appFound: Boolean, marketFound: Boolean = true, log: MutableList<String> = mutableListOf()): AppLinkOutcome =
        AppLinks.open(link, start = { log += "start:" + it.uri; appFound }, openMarket = { log += "market:$it"; marketFound })

    @Test fun installedAppLaunchesAndNothingElseHappens() {
        val log = mutableListOf<String>()
        assertEquals(AppLinkOutcome.Launched, run(parse(withFallback)!!, appFound = true, log = log))
        assertEquals(listOf("start:myapp://open?id=5"), log)
    }
    @Test fun installedAppNeverTouchesPlayStore() {
        val log = mutableListOf<String>()
        assertEquals(AppLinkOutcome.Launched, run(parse(insta)!!, appFound = true, log = log))
        assertTrue(log.none { it.startsWith("market:") })
    }
    @Test fun missingAppUsesPageFallbackFirst() {
        val log = mutableListOf<String>()
        assertEquals(AppLinkOutcome.LoadPage("https://example.com/download?a=1&b=2"), run(parse(withFallback)!!, appFound = false, log = log))
        assertTrue(log.none { it.startsWith("market:") })
    }
    @Test fun missingAppWithoutFallbackOpensPlayStoreApp() {
        val log = mutableListOf<String>()
        assertEquals(AppLinkOutcome.PlayStoreApp("com.instagram.android"), run(parse(insta)!!, appFound = false, log = log))
        assertEquals(listOf("start:https://instagram.com/_u/someone", "market:com.instagram.android"), log)
    }
    @Test fun missingAppAndPlayStoreAppOpensPlayStoreWebPage() =
        assertEquals(AppLinkOutcome.PlayStoreWeb("https://play.google.com/store/apps/details?id=com.instagram.android"),
            run(parse(insta)!!, appFound = false, marketFound = false))
    @Test fun missingCustomSchemeAppDoesNothing() {
        val log = mutableListOf<String>()
        assertEquals(AppLinkOutcome.Nothing, run(parse("tg://resolve?domain=abc")!!, appFound = false, log = log))
        assertEquals(listOf("start:tg://resolve?domain=abc"), log)
    }
    @Test fun marketUris() {
        assertEquals("market://details?id=com.a.b", AppLinks.marketUri("com.a.b"))
        assertEquals("https://play.google.com/store/apps/details?id=com.a.b", AppLinks.playStoreWebUrl("com.a.b"))
    }
}
