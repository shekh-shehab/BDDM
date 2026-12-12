package com.shekh.bddm.data

import java.net.URI

/**
 * Item 195: sign-in pages (Google / Apple / Microsoft / Firebase Auth handler pages and any OAuth
 * authorize URL) must stay in the tab that started them.
 *
 * Firebase's signInWithPopup opens a popup at <site>/__/auth/handler, which stores its "initial state" in
 * that popup's sessionStorage and then redirects to accounts.google.com. Google sends the popup back to the
 * same handler URL. If the cross-site redirect is moved into a new tab (the "open other sites in a new tab"
 * rule), the handler is loaded in a tab whose sessionStorage is empty, and Firebase shows
 * "Unable to process request due to missing initial state".
 */
object AuthFlow {
    private val idpHosts = setOf(
        "accounts.google.com",
        "appleid.apple.com",
        "login.microsoftonline.com",
        "login.live.com",
        "login.microsoft.com",
        "api.twitter.com",
        "discord.com",
        "id.twitch.tv",
    )

    private val authPathMarkers = listOf(
        "/__/auth/",
        "/oauth/",
        "/oauth2/",
        "/o/oauth2/",
        "/dialog/oauth",
        "/login/oauth",
        "/signin/oauth",
        "/i/oauth2/",
    )

    private fun parts(url: String): Triple<String, String, String>? = try {
        val u = URI(url)
        val scheme = u.scheme?.lowercase().orEmpty()
        val host = u.host?.lowercase().orEmpty()
        if ((scheme != "http" && scheme != "https") || host.isBlank()) null
        else Triple(host.removePrefix("www."), u.rawPath.orEmpty().lowercase(), u.rawQuery.orEmpty().lowercase())
    } catch (_: Exception) { null }

    /** True when [url] is one step of a sign-in: an identity provider page, an auth handler or an OAuth authorize link. */
    fun isAuthStep(url: String): Boolean {
        val (host, path, query) = parts(url) ?: return false
        if (host in idpHosts) return true
        if (authPathMarkers.any { path.contains(it) }) return true
        val keys = query.split('&').map { it.substringBefore('=') }.toSet()
        return "client_id" in keys && ("response_type" in keys || "redirect_uri" in keys)
    }

    /** True when a cross-site main-frame move from [fromUrl] to [toUrl] belongs to a sign-in and must not leave the tab. */
    fun keepInTab(fromUrl: String, toUrl: String): Boolean = isAuthStep(toUrl) || isAuthStep(fromUrl)

    /**
     * Main-frame navigation rule used by the browser: a move to a different site opens in a new tab (item 176),
     * except same-site moves, pages without a host, and sign-in steps (item 195).
     */
    fun movesToNewTab(fromUrl: String, toUrl: String): Boolean {
        val toHost = OpenPolicy.normalize(FilterEngine.hostOf(toUrl))
        val fromHost = OpenPolicy.normalize(FilterEngine.hostOf(fromUrl))
        if (toHost == null || fromHost == null || OpenPolicy.sameSite(fromHost, toHost)) return false
        return !keepInTab(fromUrl, toUrl)
    }
}
