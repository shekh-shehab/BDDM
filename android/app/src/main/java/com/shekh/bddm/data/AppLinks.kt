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
    /**
     * Item 199: an https link of a deep-link service (AppsFlyer OneLink, Branch, Firebase Dynamic Links, Adjust,
     * Singular). It may only be handed to an installed app that is not a browser; when no such app takes it, the
     * page simply keeps loading in the tab.
     */
    val requireNonBrowser: Boolean = false,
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

    /**
     * An app-link attempt is only allowed after a tap, while following a redirect that started with one, or
     * (item 199) when the page hands over by script shortly after the tap that opened it ([msSinceGesture] is the
     * time since that tap in this tab, or a negative value when there was none). Landing pages of deep-link services
     * do this: they load, then set location to an intent:// or app scheme link without a new tap.
     */
    fun mayLaunch(hasGesture: Boolean, isRedirect: Boolean, isMainFrame: Boolean, msSinceGesture: Long = -1): Boolean =
        hasGesture || (isRedirect && isMainFrame) || (msSinceGesture in 0..GESTURE_WINDOW_MS)

    /** Item 199: how long after a tap a page may still hand over to an app by script or a late redirect. */
    const val GESTURE_WINDOW_MS = 8_000L

    /**
     * Item 199: hosts of deep-link redirect services. In Chrome, Android opens these links straight in the app that
     * claims them (verified App Links), so the web page behind them is only a fallback: reddit.onelink.me answers a
     * page load with a 301 to market://details?id=com.reddit.frontpage, so a WebView that loads it never reaches the
     * installed app.
     */
    private val deepLinkHostSuffixes = listOf(
        "onelink.me",              // AppsFlyer OneLink
        "app.link", "test-app.link", "bnc.lt", // Branch
        "page.link", "app.goo.gl", // Firebase Dynamic Links
        "adj.st", "go.link", "app.adjust.com", "app.adjust.net.in", "app.adjust.world", // Adjust
        "sng.link",                // Singular
    )

    fun hostOf(url: String): String? {
        if (!isWeb(url)) return null
        val rest = url.trim().substringAfter("://", "")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':').lowercase().trimEnd('.')
        return host.ifEmpty { null }
    }

    fun isDeepLinkHost(url: String): Boolean {
        val h = hostOf(url) ?: return false
        return deepLinkHostSuffixes.any { h == it || h.endsWith(".$it") }
    }

    /** Item 199: the app hand-off for an https deep-link service link, or null for any other link. */
    fun webAppLink(url: String): AppLink? {
        if (!isDeepLinkHost(url) || url.length > MAX_LEN) return null
        return AppLink(uri = url.trim(), action = ACTION_VIEW, pkg = null, extras = emptyMap(), fallbackUrl = null,
            fromIntentUri = false, requireNonBrowser = true)
    }

    /**
     * Turns a non-http link into something safe to start, or null when it must not be started.
     * [ownPackage] is BDDM's own package: it is never a valid target.
     */
    fun parse(url: String, ownPackage: String): AppLink? {
        val t = url.trim()
        val scheme = schemeOf(t) ?: return null
        if (scheme == "http" || scheme == "https") return null
        if (scheme == "intent") return parseIntentUri(t, ownPackage)
        if (scheme == "android-app") return parseAndroidAppUri(t, ownPackage)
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
     * Item 199: `android-app://<package>/<scheme>/<host>[/<path>]` (the form Intent.URI_ANDROID_APP_SCHEME
     * reads). Only the package, scheme, host, path, query and fragment are used, never extras or components.
     */
    private fun parseAndroidAppUri(url: String, ownPackage: String): AppLink? {
        if (url.length > MAX_LEN) return null
        val rest = url.substring("android-app:".length).removePrefix("//")
        if (rest.isEmpty()) return null
        val noFrag = rest.substringBefore('#')
        val pkg = noFrag.substringBefore('/').substringBefore('?')
        if (!packageRe.matches(pkg) || pkg == ownPackage) return null
        val parts = rest.removePrefix(pkg).removePrefix("/")
        // A bare package (no scheme/host) would just start the app's home screen: not an app link, not started.
        if (parts.isEmpty() || parts.startsWith("?") || parts.startsWith("#")) return null
        val s = parts.substringBefore('/').substringBefore('?').substringBefore('#').lowercase()
        if (!schemeRe.matches(s) || s in blockedSchemes) return null
        val afterScheme = parts.substring(s.length).removePrefix("/")
        if (afterScheme.isEmpty() || afterScheme.startsWith("?") || afterScheme.startsWith("#")) return null
        return AppLink("$s://$afterScheme", ACTION_VIEW, pkg, emptyMap(), null, fromIntentUri = true)
    }

    /**
     * Starts [link] through [start] (true = started, false = no app could handle it) and, only when it was not
     * started, works out the fallback: the page's own browser_fallback_url, else the Play Store for the package.
     */
    fun open(link: AppLink, start: (AppLink) -> Boolean, openMarket: (String) -> Boolean): AppLinkOutcome {
        if (start(link)) return AppLinkOutcome.Launched
        if (link.requireNonBrowser) return AppLinkOutcome.Nothing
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
