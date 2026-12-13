package com.shekh.bddm.data

import java.net.URLDecoder

/**
 * Item 197: "Open in app" links inside the BDDM browser.
 *
 * Pages hand a tap over to an installed app with an `intent://...#Intent;...;end` link or a custom scheme such as
 * `instagram://`, `tg://`, `fb://`, `vnd.youtube:`. BDDM used to swallow every non-http link without starting anything,
 * so the page believed the app was missing and sent the user on to its Play Store page. This is the pure part: it
 * decides what a link means and how it is made safe. The Android part (starting the activity) lives in
 * `browser/AppLinkLauncher`. The app is started directly and "not found" is only learned from the start itself,
 * because on Android 11+ a pre-check with resolveActivity/queryIntentActivities sees almost no installed app.
 */
data class AppLink(
    /** The data URI to open (null only for a package-only intent). */
    val uri: String?,
    val action: String,
    val pkg: String?,
    /** Only string extras (`S.key=value`), never the fallback url. */
    val extras: Map<String, String>,
    /** http(s) page to load when the app is missing (`S.browser_fallback_url`). */
    val fallbackUrl: String?,
    /** True for `intent://` links, false for a plain custom scheme link. */
    val fromIntentUri: Boolean,
)

sealed class AppLinkOutcome {
    object Launched : AppLinkOutcome()
    /** The app was missing: load this http(s) page in the tab. */
    data class LoadPage(val url: String) : AppLinkOutcome()
    /** The app was missing and the Play Store app was opened for [pkg]. */
    data class PlayStoreApp(val pkg: String) : AppLinkOutcome()
    /** The app and the Play Store app were both missing: load the Play Store web page. */
    data class PlayStoreWeb(val url: String) : AppLinkOutcome()
    /** Nothing could be opened; stay on the page. */
    object Nothing : AppLinkOutcome()
}

object AppLinks {
    const val ACTION_VIEW = "android.intent.action.VIEW"

    /** Schemes that must never be started as an app link. */
    private val blockedSchemes = setOf(
        "javascript", "file", "content", "data", "blob", "about", "vbscript", "view-source", "chrome", "intent",
        "android-app", "filesystem", "ftp", "ws", "wss", "magnet", "bddm",
    )
    private val schemeRe = Regex("^[A-Za-z][A-Za-z0-9+.-]*$")
    private val packageRe = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private const val FALLBACK_KEY = "browser_fallback_url"

    fun isWeb(url: String): Boolean {
        val s = schemeOf(url) ?: return false
        return s == "http" || s == "https"
    }

    fun schemeOf(url: String): String? {
        val t = url.trim()
        val i = t.indexOf(':')
        if (i <= 0) return null
        val s = t.substring(0, i)
        return if (schemeRe.matches(s)) s.lowercase() else null
    }

    /** An app-link attempt is only allowed after a tap, or while following a redirect that started with one. */
    fun mayLaunch(hasGesture: Boolean, isRedirect: Boolean, isMainFrame: Boolean): Boolean =
        hasGesture || (isRedirect && isMainFrame)

    /**
     * Turns a non-http link into something safe to start, or null when it must not be started.
     * [ownPackage] is BDDM's own package: it is never a valid target.
     */
    fun parse(url: String, ownPackage: String): AppLink? {
        val t = url.trim()
        val scheme = schemeOf(t) ?: return null
        if (scheme == "http" || scheme == "https") return null
        if (scheme == "intent") return parseIntentUri(t, ownPackage)
        if (scheme in blockedSchemes) return null
        if (t.length > MAX_LEN) return null
        return AppLink(uri = t, action = ACTION_VIEW, pkg = null, extras = emptyMap(), fallbackUrl = null, fromIntentUri = false)
    }

    private fun parseIntentUri(url: String, ownPackage: String): AppLink? {
        if (url.length > MAX_LEN) return null
        val marker = url.indexOf("#Intent;")
        if (marker < 0) return null
        val dataPart = url.substring("intent:".length, marker)
        val tokens = url.substring(marker + "#Intent;".length).split(';')
        var scheme: String? = null
        var pkg: String? = null
        var action: String? = null
        var fallback: String? = null
        val extras = LinkedHashMap<String, String>()
        for (tok in tokens) {
            if (tok == "end") break
            // A selector (SEL) would let the page redirect the intent somewhere else: drop it and anything after.
            if (tok == "SEL") break
            val eq = tok.indexOf('=')
            if (eq <= 0) continue
            val key = tok.substring(0, eq)
            val value = decode(tok.substring(eq + 1))
            when {
                key == "scheme" -> scheme = value.lowercase()
                key == "package" -> pkg = value
                key == "action" -> action = value
                key == "S.$FALLBACK_KEY" -> fallback = value
                key.startsWith("S.") && key.length > 2 && extras.size < MAX_EXTRAS -> extras[key.substring(2)] = value
                // component, category, launchFlags, type, sourceBounds, selector, non-string extras: ignored on purpose.
            }
        }
        if (pkg != null && (!packageRe.matches(pkg) || pkg == ownPackage)) return null
        val act = action ?: ACTION_VIEW
        if (act != ACTION_VIEW && act.startsWith("android.")) return null
        val webFallback = fallback?.takeIf { isWeb(it) }
        var uri: String? = null
        if (dataPart.isNotEmpty()) {
            val s = scheme ?: return null
            if (!schemeRe.matches(s) || s in blockedSchemes) return null
            // http(s) data without a target package would just start another browser.
            if ((s == "http" || s == "https") && pkg == null) return null
            uri = "$s:$dataPart"
        } else if (pkg == null) {
            return null
        }
        return AppLink(uri, act, pkg, extras, webFallback, fromIntentUri = true)
    }

    /**
     * Starts [link] through [start] (true = started, false = no app could handle it) and, only when it was not
     * started, works out the fallback: the page's own browser_fallback_url, else the Play Store for the package.
     */
    fun open(link: AppLink, start: (AppLink) -> Boolean, openMarket: (String) -> Boolean): AppLinkOutcome {
        if (start(link)) return AppLinkOutcome.Launched
        link.fallbackUrl?.let { return AppLinkOutcome.LoadPage(it) }
        val pkg = link.pkg
        if (link.fromIntentUri && pkg != null) {
            if (openMarket(pkg)) return AppLinkOutcome.PlayStoreApp(pkg)
            return AppLinkOutcome.PlayStoreWeb(playStoreWebUrl(pkg))
        }
        return AppLinkOutcome.Nothing
    }

    fun marketUri(pkg: String) = "market://details?id=$pkg"
    fun playStoreWebUrl(pkg: String) = "https://play.google.com/store/apps/details?id=$pkg"

    private fun decode(s: String): String =
        try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }

    private const val MAX_LEN = 8192
    private const val MAX_EXTRAS = 16
}
