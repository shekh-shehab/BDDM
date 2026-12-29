package com.shekh.bddm.data

import java.net.URI
import java.util.Locale

/**
 * Item 218: pure decision logic for automatic Wi-Fi <-> mobile data fallback
 * in the BDDM Android browser.
 */
enum class FallbackTransport {
    WIFI,
    CELLULAR;

    fun opposite(): FallbackTransport = when (this) {
        WIFI -> CELLULAR
        CELLULAR -> WIFI
    }

    /** Brief English notice shown once when a page opens over the fallback network. */
    fun openedNotice(): String = when (this) {
        CELLULAR -> "Opened using mobile data"
        WIFI -> "Opened using Wi-Fi"
    }

    /** Accessibility label for the persistent address bar indicator. */
    fun indicatorLabel(): String = when (this) {
        CELLULAR -> "Using mobile data"
        WIFI -> "Using Wi-Fi"
    }

    /** Detail text shown if the user taps the address bar indicator. */
    fun detailNotice(): String = when (this) {
        CELLULAR -> "Using mobile data for this site"
        WIFI -> "Using Wi-Fi for this site"
    }
}

object NetworkFallbackPolicy {
    /** How long a main-frame load may stay stuck before it is treated as a connection hang. */
    const val HANG_TIMEOUT_MS = 12_000L

    /** How long a site's working fallback transport is remembered until networks change. */
    const val CACHE_TTL_MS = 15L * 60L * 1000L

    /** WebView progress (%) at or above which response headers/body are already arriving. */
    const val PROGRESS_COMMIT_THRESHOLD = 30

    // Mirror WebViewClient.ERROR_* constants so this file stays pure JVM for unit tests.
    const val ERROR_HOST_LOOKUP = -2
    const val ERROR_CONNECT = -6
    const val ERROR_IO = -7
    const val ERROR_TIMEOUT = -8
    const val ERROR_FAILED_SSL_HANDSHAKE = -11

    private val MULTI_PART_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.bd", "org.bd", "net.bd", "gov.bd", "edu.bd", "ac.bd",
        "com.au", "net.au", "org.au", "gov.au",
        "co.in", "org.in", "gov.in", "ac.in",
        "co.jp", "ne.jp", "or.jp", "go.jp",
        "com.br", "com.mx", "com.tr", "com.sg", "com.my", "com.pk", "com.cn", "com.hk", "com.tw",
        "co.kr", "co.nz", "co.za", "co.id",
    )

    /** True only for connection-level failures (DNS, TCP connect/reset, timeout, TLS handshake failure). */
    fun isFallbackError(errorCode: Int): Boolean = when (errorCode) {
        ERROR_HOST_LOOKUP,
        ERROR_CONNECT,
        ERROR_IO,
        ERROR_TIMEOUT,
        ERROR_FAILED_SSL_HANDSHAKE -> true
        else -> false
    }

    fun isHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
    }

    /**
     * Extracts and normalizes a routable host from a URL or bare host string.
     * Returns null for blank, non-routable, or loopback/localhost addresses.
     */
    fun normalizeHost(urlOrHost: String?): String? {
        if (urlOrHost.isNullOrBlank()) return null
        val trimmed = urlOrHost.trim()
        val rawHost = if (trimmed.contains("://")) {
            try {
                URI(trimmed).host
            } catch (_: Exception) {
                // Fallback for URLs with unencoded characters
                val afterScheme = trimmed.substringAfter("://")
                val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
                val withoutUser = authority.substringAfterLast('@')
                if (withoutUser.startsWith("[")) {
                    withoutUser.substringAfter('[').substringBefore(']')
                } else {
                    withoutUser.substringBefore(':')
                }
            }
        } else {
            trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
                .let { if (it.startsWith("[")) it.substringAfter('[').substringBefore(']') else it.substringBefore(':') }
        }
        val host = rawHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
        if (host.isBlank()) return null
        if (host == "localhost" || host.endsWith(".localhost") || host == "::1" || host == "0.0.0.0" || host.startsWith("127.")) {
            return null
        }
        return host.removePrefix("www.")
    }

    /**
     * Computes a site key (e.g. "sub.example.com" -> "example.com", "a.b.com.bd" -> "b.com.bd")
     * so navigating across subdomains of a site reuses the working fallback connection.
     */
    fun siteKey(urlOrHost: String?): String? {
        val host = normalizeHost(urlOrHost) ?: return null
        // IPv4 or IPv6 literal: keep as-is
        if (host.contains(':') || host.all { it.isDigit() || it == '.' }) return host
        val parts = host.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return host
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (lastTwo in MULTI_PART_SUFFIXES && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    fun isSameSite(a: String?, b: String?): Boolean {
        val ka = siteKey(a) ?: return false
        val kb = siteKey(b) ?: return false
        return ka == kb
    }

    /**
     * Decides whether a WebView main-frame error should trigger fallback, and which transport to try.
     * Returns null when no fallback should happen.
     */
    fun shouldTriggerFallback(
        enabled: Boolean,
        isMainFrame: Boolean,
        url: String?,
        errorCode: Int,
        alreadyTriedForLoad: Boolean,
        defaultTransport: FallbackTransport?,
    ): FallbackTransport? {
        if (!enabled || !isMainFrame || alreadyTriedForLoad || defaultTransport == null) return null
        if (!isHttpUrl(url)) return null
        if (normalizeHost(url) == null) return null
        if (!isFallbackError(errorCode)) return null
        return defaultTransport.opposite()
    }

    /**
     * Decides whether a page that has been stuck loading past HANG_TIMEOUT_MS should trigger fallback.
     */
    fun shouldTriggerHangFallback(
        enabled: Boolean,
        url: String?,
        progress: Int,
        committedVisible: Boolean,
        alreadyTriedForLoad: Boolean,
        defaultTransport: FallbackTransport?,
    ): FallbackTransport? {
        if (!enabled || alreadyTriedForLoad || defaultTransport == null) return null
        if (committedVisible || progress >= PROGRESS_COMMIT_THRESHOLD) return null
        if (!isHttpUrl(url)) return null
        if (normalizeHost(url) == null) return null
        return defaultTransport.opposite()
    }
}

/**
 * Remembers per site which fallback transport worked for a limited time,
 * and clears cleanly when the device's default network changes.
 */
class FallbackHostCache(
    private val ttlMs: Long = NetworkFallbackPolicy.CACHE_TTL_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class Entry(val transport: FallbackTransport, val expiresAt: Long)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun remember(urlOrHost: String?, transport: FallbackTransport) {
        val key = NetworkFallbackPolicy.siteKey(urlOrHost) ?: return
        entries[key] = Entry(transport, nowMs() + ttlMs)
    }

    @Synchronized
    fun lookup(urlOrHost: String?): FallbackTransport? {
        val key = NetworkFallbackPolicy.siteKey(urlOrHost) ?: return null
        val e = entries[key] ?: return null
        if (nowMs() >= e.expiresAt) {
            entries.remove(key)
            return null
        }
        return e.transport
    }

    @Synchronized
    fun forget(urlOrHost: String?) {
        val key = NetworkFallbackPolicy.siteKey(urlOrHost) ?: return
        entries.remove(key)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

/** Pure parser for HTTP proxy request lines used by LoopbackNetworkProxy. */
object LoopbackProxyParser {
    sealed class ParsedRequest {
        data class Connect(val host: String, val port: Int) : ParsedRequest()
        data class PlainHttp(
            val method: String,
            val host: String,
            val port: Int,
            val originPath: String,
            val version: String,
        ) : ParsedRequest()
    }

    fun parseRequestLine(line: String): ParsedRequest? {
        val parts = line.trim().split(' ').filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val target = parts[1]
        val version = parts[2]
        if (!version.startsWith("HTTP/")) return null

        if (method == "CONNECT") {
            val (host, port) = parseHostPort(target, defaultPort = 443) ?: return null
            return ParsedRequest.Connect(host, port)
        }

        if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
            val defaultPort = if (target.startsWith("https://", ignoreCase = true)) 443 else 80
            val afterScheme = target.substringAfter("://")
            val slashIdx = afterScheme.indexOf('/')
            val authority = if (slashIdx >= 0) afterScheme.substring(0, slashIdx) else afterScheme
            val path = if (slashIdx >= 0) afterScheme.substring(slashIdx) else "/"
            val (host, port) = parseHostPort(authority.substringAfterLast('@'), defaultPort) ?: return null
            return ParsedRequest.PlainHttp(method, host, port, path.ifBlank { "/" }, version)
        }
        return null
    }

    fun parseHostPort(authority: String, defaultPort: Int): Pair<String, Int>? {
        val s = authority.trim()
        if (s.isEmpty()) return null
        return if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close <= 1) return null
            val host = s.substring(1, close)
            val rest = s.substring(close + 1)
            val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: return null else defaultPort
            if (port !in 1..65535) return null
            host to port
        } else {
            val colon = s.lastIndexOf(':')
            if (colon > 0) {
                val host = s.substring(0, colon)
                val port = s.substring(colon + 1).toIntOrNull() ?: return null
                if (host.isBlank() || port !in 1..65535) return null
                host to port
            } else {
                s to defaultPort
            }
        }
    }

    /** Rewrites proxy headers for plain HTTP upstream forwarding (forces Connection: close for clean framing). */
    fun rewritePlainHttpHeaders(headers: List<String>, host: String, port: Int): List<String> {
        val out = ArrayList<String>(headers.size + 2)
        var hasHost = false
        for (h in headers) {
            val name = h.substringBefore(':').trim().lowercase(Locale.ROOT)
            if (name == "proxy-connection" || name == "proxy-authorization" || name == "connection") continue
            if (name == "host") hasHost = true
            out.add(h)
        }
        if (!hasHost) {
            out.add(if (port == 80) "Host: $host" else "Host: $host:$port")
        }
        out.add("Connection: close")
        return out
    }
}


/**
 * Item 219: what the hang timer should do after a navigation event.
 * START: arm a new 12 s timer for [generation]. KEEP: leave a running timer alone. CANCEL: drop it.
 */
enum class TimerAction { NONE, START, KEEP, CANCEL }

data class TimerDecision(val action: TimerAction, val generation: Int = 0)

enum class FinishKind {
    /** onPageFinished of an older navigation that was aborted when a newer one started. */
    STALE,
    /** The load that failed over to the other network was stopped; says nothing about the fallback load. */
    FALLBACK_ABORT,
    /** The current navigation ended before the server answered (for example the user stopped it). */
    STOPPED_BEFORE_RESPONSE,
    /** The current navigation ended after the server answered. */
    FINISHED,
}

/**
 * Item 219: per-tab navigation state for the Wi-Fi <-> mobile data hang fallback.
 *
 * The timer is armed when a main-frame request starts (shouldInterceptRequest, or the app's own
 * loadUrl call), not in onPageStarted, which Chromium WebView posts only once the navigation has
 * committed, i.e. after the server answered. onPageStarted / onPageCommitVisible mean "the server
 * answered" and cancel the timer.
 *
 * Every navigation gets a generation number so late callbacks from an older navigation (an aborted
 * load posts onPageFinished with net::ERR_ABORTED) cannot cancel or disturb the current one.
 */
class FallbackNavigationTracker {
    var generation: Int = 0
        private set
    var url: String? = null
        private set

    /** True from the moment the main-frame request starts until the server answers. */
    var waitingForResponse: Boolean = false
        private set
    var responded: Boolean = false
        private set

    private var unfinished = 0
    private var staleFinishes = 0
    private var awaitingIntercept = false
    private var appLoadUrl: String? = null
    private var download = false

    /** Fallback decided (hang or error) and the alternate network is being prepared or used. */
    var fallbackActive: Boolean = false
        private set
    private var fallbackAbortExpected = false
    var fallbackLoadIssued: Boolean = false
        private set
    var fallbackResponded: Boolean = false
        private set
    var fallbackFailed: Boolean = false
        private set

    private fun sameUrl(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return a.substringBefore('#') == b.substringBefore('#')
    }

    private fun beginNavigation(newUrl: String, expectIntercept: Boolean): TimerDecision {
        if (unfinished > 0) staleFinishes += unfinished
        unfinished += 1
        generation += 1
        url = newUrl
        waitingForResponse = true
        responded = false
        download = false
        awaitingIntercept = expectIntercept
        appLoadUrl = if (expectIntercept) newUrl else null
        fallbackActive = false
        fallbackAbortExpected = false
        fallbackLoadIssued = false
        fallbackResponded = false
        fallbackFailed = false
        return TimerDecision(TimerAction.START, generation)
    }

    /** The app itself is loading [loadUrl] in this tab (address bar, new tab, link moved to this tab). */
    fun onAppLoad(loadUrl: String): TimerDecision {
        if (fallbackActive && fallbackLoadIssued.not() && sameUrl(loadUrl, url)) {
            // The fallback retry of the page that failed.
            fallbackLoadIssued = true
            return TimerDecision(TimerAction.CANCEL, generation)
        }
        if (!NetworkFallbackPolicy.isHttpUrl(loadUrl)) {
            awaitingIntercept = false
            return TimerDecision(TimerAction.NONE, generation)
        }
        return beginNavigation(loadUrl, expectIntercept = true)
    }

    /** A main-frame request started (WebViewClient.shouldInterceptRequest, isForMainFrame). */
    fun onMainFrameRequest(requestUrl: String, blocked: Boolean = false): TimerDecision {
        if (!NetworkFallbackPolicy.isHttpUrl(requestUrl)) return TimerDecision(TimerAction.NONE, generation)
        if (blocked) {
            if (waitingForResponse) {
                waitingForResponse = false
                return TimerDecision(TimerAction.CANCEL, generation)
            }
            return TimerDecision(TimerAction.NONE, generation)
        }
        if (fallbackActive) {
            // Request of the fallback retry (or a redirect hop we cannot see). Never re-arm.
            fallbackLoadIssued = true
            url = requestUrl
            return TimerDecision(TimerAction.CANCEL, generation)
        }
        if (awaitingIntercept && waitingForResponse) {
            // The request for the load the app just started.
            awaitingIntercept = false
            url = requestUrl
            return TimerDecision(TimerAction.KEEP, generation)
        }
        if (awaitingIntercept && !waitingForResponse && sameUrl(requestUrl, appLoadUrl)) {
            // App load already answered (fast response) before its request callback reached the main thread.
            awaitingIntercept = false
            return TimerDecision(TimerAction.NONE, generation)
        }
        return beginNavigation(requestUrl, expectIntercept = false)
    }

    /** onPageStarted / onPageCommitVisible: the navigation committed, so the server answered. */
    fun onCommitted(committedUrl: String?): TimerDecision {
        if (fallbackActive) {
            if (fallbackLoadIssued) fallbackResponded = true
            responded = true
            waitingForResponse = false
            return TimerDecision(TimerAction.CANCEL, generation)
        }
        if (!waitingForResponse && responded) return TimerDecision(TimerAction.NONE, generation)
        responded = true
        waitingForResponse = false
        if (committedUrl != null && NetworkFallbackPolicy.isHttpUrl(committedUrl)) url = committedUrl
        return TimerDecision(TimerAction.CANCEL, generation)
    }

    fun onDownloadStarted(): TimerDecision {
        download = true
        waitingForResponse = false
        return TimerDecision(TimerAction.CANCEL, generation)
    }

    /** Main-frame network error on the normal network, before any fallback. */
    fun onMainFrameError(): TimerDecision {
        waitingForResponse = false
        awaitingIntercept = false
        return TimerDecision(TimerAction.CANCEL, generation)
    }

    /** Fallback was triggered for [failedUrl]; the failed load will be stopped (abort finish expected). */
    fun beginFallback(failedUrl: String, stopFailedLoad: Boolean) {
        fallbackActive = true
        // The failed navigation still ends with onPageFinished (after an error, or ERR_ABORTED after stopLoading).
        fallbackAbortExpected = true
        fallbackLoadIssued = false
        fallbackResponded = false
        fallbackFailed = false
        waitingForResponse = false
        awaitingIntercept = false
        url = failedUrl
    }

    /** The alternate network could not be used; the tab stays on the normal network. */
    fun fallbackUnavailable() {
        fallbackActive = false
        fallbackAbortExpected = false
        fallbackLoadIssued = false
    }

    /** The fallback load itself failed with a network error. */
    fun onFallbackFailed() {
        fallbackFailed = true
        fallbackActive = false
        fallbackAbortExpected = false
    }

    fun onFinished(finishedUrl: String?): FinishKind {
        if (staleFinishes > 0) {
            staleFinishes -= 1
            if (unfinished > 0) unfinished -= 1
            return FinishKind.STALE
        }
        if (fallbackActive && fallbackAbortExpected) {
            fallbackAbortExpected = false
            if (unfinished > 0) unfinished -= 1
            return FinishKind.FALLBACK_ABORT
        }
        if (unfinished > 0) unfinished -= 1
        if (waitingForResponse && !responded) {
            waitingForResponse = false
            awaitingIntercept = false
            return FinishKind.STOPPED_BEFORE_RESPONSE
        }
        return FinishKind.FINISHED
    }

    /** True when the hang timer armed for [timerGeneration] may still trigger fallback. */
    fun timerStillValid(timerGeneration: Int): Boolean =
        timerGeneration == generation && waitingForResponse && !responded && !download && !fallbackActive

    /** Only a fallback load that was actually issued and answered may be remembered as working. */
    fun fallbackIssued(): Boolean = fallbackLoadIssued

    fun shouldCacheFallbackSuccess(): Boolean =
        fallbackActive && fallbackLoadIssued && fallbackResponded && !fallbackFailed

    fun reset() {
        waitingForResponse = false
        responded = false
        unfinished = 0
        staleFinishes = 0
        awaitingIntercept = false
        download = false
        fallbackActive = false
        fallbackAbortExpected = false
        fallbackLoadIssued = false
        fallbackResponded = false
        fallbackFailed = false
        generation += 1
    }
}
