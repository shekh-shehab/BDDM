package com.shekh.bddm.data

import android.content.SharedPreferences
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Bug 153: which Referer a video stream wants (Android 1.7.8; the same idea as the PC app's referer.go).
 *
 * Streaming sites often play their video in a player frame from another site (anikoto -> megaplay.buzz)
 * and the video server only accepts the Referer the browser really sent there: the player site's address
 * ("https://megaplay.buzz/"), nothing else. Anything else gets a 403.
 *
 * Order tried: the Referer BDDM already has (so sites that work today do not change), then the player's
 * site only, the player's full address, the tab's page. Only a 401/403 moves on to the next one.
 */
object Referers {
    enum class Kind { ORIGIN, FRAME, PAGE }
    data class Choice(val kind: Kind, val value: String)

    const val ONLY_OWN_PLAYER =
        "This site only allows its own video player, so BDDM can't download this video directly. " +
            "Play it in the BDDM browser and try again."

    /** The Referers worth trying for a stream: the player's site only, the player's full address, the tab's page. */
    fun choices(frame: String, page: String): List<Choice> {
        val out = ArrayList<Choice>()
        fun add(kind: Kind, raw: String) {
            val v = raw.trim().substringBefore('#')
            if (!(v.startsWith("http://") || v.startsWith("https://")) || out.any { it.value == v }) return
            out.add(Choice(kind, v))
        }
        BrowserAuth.originOf(frame).takeIf { it.isNotBlank() }?.let { add(Kind.ORIGIN, "$it/") }
        add(Kind.FRAME, frame)
        add(Kind.PAGE, page)
        return out
    }

    /** What to try, in order: [current] first (may be blank = no Referer), a remembered kind next, then the rest. */
    fun candidates(current: String, frame: String, page: String, remembered: Kind? = null): List<String> {
        val cur = current.trim()
        val all = choices(frame, page)
        val ordered = if (remembered == null) all else all.sortedBy { if (it.kind == remembered) 0 else 1 }
        val out = ArrayList<String>()
        out.add(cur)
        for (c in ordered) if (c.value != cur && c.value !in out) out.add(c.value)
        return out
    }

    sealed interface Result {
        /** Nothing to change: the current Referer works, or the answer was not a 401/403 (so it is not a Referer matter). */
        data class Keep(val referer: String) : Result
        /** The current Referer was refused and this one answered 2xx. */
        data class Chosen(val referer: String, val kind: Kind?) : Result
        /** Every Referer was refused with 401/403. */
        object AllRefused : Result
    }

    /** [status] returns the HTTP status for (url, referer), or -1 when the request failed. */
    fun resolve(
        url: String, current: String, frame: String, page: String,
        remembered: Kind? = null, status: (String, String) -> Int,
    ): Result {
        val list = candidates(current, frame, page, remembered)
        for ((i, ref) in list.withIndex()) {
            val code = status(url, ref)
            if (code in 200..299) {
                if (i == 0) return Result.Keep(ref)
                val kind = choices(frame, page).firstOrNull { it.value == ref }?.kind
                return Result.Chosen(ref, kind)
            }
            if (code != 401 && code != 403) return Result.Keep(current)
        }
        // Only worth reporting when there was something else to try; a lone refused Referer is just a refusal.
        return if (list.size > 1) Result.AllRefused else Result.Keep(current)
    }

    // ---- what the browser saw for each stream (memory only) ----

    private class Seen(val frame: String, val page: String)
    private val seen = object : LinkedHashMap<String, Seen>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>?) = size > 300
    }

    /** Called by the detector for every stream it lists: the player frame and the tab page it came from. */
    fun noteStream(url: String, frame: String, tabPage: String) {
        if (frame.isBlank() && tabPage.isBlank()) return
        val k = MediaClassifier.key(url)
        synchronized(seen) {
            val old = seen[k]
            seen[k] = Seen(frame.ifBlank { old?.frame.orEmpty() }, tabPage.ifBlank { old?.page.orEmpty() })
        }
    }

    fun frameFor(url: String): String = synchronized(seen) { seen[MediaClassifier.key(url)]?.frame.orEmpty() }
    fun pageFor(url: String): String = synchronized(seen) { seen[MediaClassifier.key(url)]?.page.orEmpty() }

    // ---- what worked for each video server (kept across restarts) ----

    class Memory(private val prefs: SharedPreferences? = null) {
        private val picks = HashMap<String, String>()
        init {
            try {
                val raw = prefs?.getString("picks", null)
                if (raw != null) { val o = JSONObject(raw); for (k in o.keys()) picks[k] = o.getString(k) }
            } catch (_: Exception) { }
        }

        @Synchronized fun get(host: String): Kind? =
            picks[host.lowercase()]?.let { s -> Kind.values().firstOrNull { it.name == s } }

        @Synchronized fun remember(host: String, kind: Kind?) {
            val h = host.lowercase()
            if (h.isBlank() || kind == null || picks[h] == kind.name) return
            if (picks.size >= 500) picks.clear()
            picks[h] = kind.name
            try { prefs?.edit()?.putString("picks", JSONObject(picks as Map<*, *>).toString())?.apply() } catch (_: Exception) { }
        }
    }

    @Volatile var memory = Memory()

    fun attach(prefs: SharedPreferences) { memory = Memory(prefs) }

    // ---- the real request (Android only) ----

    /** GET the first bytes of [url] with [referer]; returns the HTTP status, or -1 on a network error. */
    fun httpStatus(url: String, referer: String): Int = try {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 10000
            c.instanceFollowRedirects = true
            BrowserAuth.headers(url, referer).forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.setRequestProperty("Range", "bytes=0-1023")
            c.responseCode
        } finally { c.disconnect() }
    } catch (_: Exception) { -1 }

    /** Resolves the Referer for a stream with real requests and remembers what worked for the video server. */
    fun resolveLive(url: String, current: String, frame: String, page: String): Result {
        val host = BrowserAuth.hostOf(url)
        val r = resolve(url, current, frame, page, memory.get(host), ::httpStatus)
        if (r is Result.Chosen) memory.remember(host, r.kind)
        return r
    }
}
