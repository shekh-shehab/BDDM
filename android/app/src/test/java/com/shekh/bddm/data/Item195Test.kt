package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/**
 * Item 195: dolphinradar.com sign-in showed Firebase's "missing initial state" error in the BDDM browser.
 * The site uses signInWithPopup on Android: window.open(<site>/fb-auth/__/auth/handler) -> accounts.google.com
 * -> back to the same handler. BDDM moved every cross-site redirect into a new tab, so the handler was reopened
 * in a tab with empty sessionStorage.
 */
class Item195Test {
    private val handler = "https://www.dolphinradar.com/fb-auth/__/auth/handler?apiKey=k&appName=%5BDEFAULT%5D&authType=signInViaPopup&providerId=google.com&eventId=1234"
    private val google = "https://accounts.google.com/o/oauth2/auth?client_id=804901841922-x.apps.googleusercontent.com&redirect_uri=https%3A%2F%2Fwww.dolphinradar.com%2Ffb-auth%2F__%2Fauth%2Fhandler&response_type=code&scope=openid%20email&state=abc"
    private val googleSignin = "https://accounts.google.com/v3/signin/identifier?continue=https%3A%2F%2Faccounts.google.com%2Fo%2Foauth2%2Fauth"
    private val backToHandler = "https://www.dolphinradar.com/fb-auth/__/auth/handler?state=abc&code=4%2F0A&scope=email"

    /** What the popup tab does, hop by hop: true means BDDM would move that hop into a new tab. */
    private fun hops(vararg urls: String): List<Boolean> =
        urls.toList().zipWithNext { from, to -> AuthFlow.movesToNewTab(from, to) }

    @Test fun popupHandlerToGoogleStaysInThePopupTab() {
        assertFalse(AuthFlow.movesToNewTab(handler, google))
    }

    @Test fun wholeFirebasePopupFlowStaysInOneTab() {
        assertEquals(listOf(false, false, false), hops(handler, google, googleSignin, backToHandler))
    }

    @Test fun googleReturningToTheSiteStaysInTheTab() {
        assertFalse(AuthFlow.movesToNewTab(googleSignin, "https://www.dolphinradar.com/dashboard"))
        assertFalse(AuthFlow.movesToNewTab("https://accounts.google.com/signin/oauth/consent", "https://example.org/callback?code=1"))
    }

    @Test fun plainSiteToSiteMovesStillOpenInANewTab() {
        assertTrue(AuthFlow.movesToNewTab("https://example.com/page", "https://other-site.net/watch"))
        assertTrue(AuthFlow.movesToNewTab("https://www.dolphinradar.com/", "https://ads.example-popunder.com/x?id=1"))
    }

    @Test fun sameSiteAndBlankSourceStillStayPut() {
        assertFalse(AuthFlow.movesToNewTab("https://www.dolphinradar.com/", "https://dolphinradar.com/login"))
        assertFalse(AuthFlow.movesToNewTab("", handler))
        assertFalse(AuthFlow.movesToNewTab("about:blank", handler))
    }

    @Test fun siteToItsOwnHandlerIsNotDiverted() {
        // same site as the page, and an auth step anyway
        assertFalse(AuthFlow.movesToNewTab("https://www.dolphinradar.com/login", handler))
        // a handler served from another domain (default <project>.firebaseapp.com authDomain)
        assertFalse(AuthFlow.movesToNewTab("https://example.com/login", "https://my-app.firebaseapp.com/__/auth/handler?apiKey=k"))
    }

    @Test fun recognisesCommonSignInPages() {
        assertTrue(AuthFlow.isAuthStep("https://accounts.google.com/"))
        assertTrue(AuthFlow.isAuthStep("https://appleid.apple.com/auth/authorize?client_id=x&response_type=code"))
        assertTrue(AuthFlow.isAuthStep("https://login.microsoftonline.com/common/oauth2/v2.0/authorize?client_id=x"))
        assertTrue(AuthFlow.isAuthStep("https://www.facebook.com/v18.0/dialog/oauth?client_id=1&redirect_uri=x"))
        assertTrue(AuthFlow.isAuthStep("https://github.com/login/oauth/authorize?client_id=1"))
        assertTrue(AuthFlow.isAuthStep("https://auth.example.com/authorize?client_id=1&response_type=code&redirect_uri=x"))
    }

    @Test fun ordinaryPagesAreNotSignInSteps() {
        assertFalse(AuthFlow.isAuthStep("https://www.dolphinradar.com/"))
        assertFalse(AuthFlow.isAuthStep("https://example.com/watch?v=1"))
        assertFalse(AuthFlow.isAuthStep("https://example.com/ads?client_id=5"))
        assertFalse(AuthFlow.isAuthStep("https://example.com/accounts.google.com"))
        assertFalse(AuthFlow.isAuthStep("about:blank"))
        assertFalse(AuthFlow.isAuthStep("javascript:void(0)"))
        assertFalse(AuthFlow.isAuthStep(""))
    }

    @Test fun noPopupTabIsLeftBehindForTheSignInHops() {
        // Before the fix the first hop (handler -> Google) was a "new tab" move; now none of them are.
        assertTrue(hops(handler, google, backToHandler).none { it })
    }
}
