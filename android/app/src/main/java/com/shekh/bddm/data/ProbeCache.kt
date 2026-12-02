package com.shekh.bddm.data

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Item 143: "Reading video details…" on YouTube was slow. The same page was asked
 * about several times (the browser's media sheet, the queue sheet and the page
 * fallback each started their own yt-dlp run). Results are now kept for the
 * session and a second request for the same video waits for the run already going.
 */
class ProbeCache<T>(
    private val ttlMs: Long = 30 * 60 * 1000L,
    private val max: Int = 64,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private class Entry<T>(val value: T, val at: Long)
    private class Flight<T> { val done = CountDownLatch(1); @Volatile var value: T? = null; @Volatile var error: Throwable? = null }

    private val map = LinkedHashMap<String, Entry<T>>(16, 0.75f, true)
    private val flights = ConcurrentHashMap<String, Flight<T>>()

    @Synchronized
    fun get(url: String): T? {
        val k = key(url)
        val e = map[k] ?: return null
        if (clock() - e.at > ttlMs) { map.remove(k); return null }
        return e.value
    }

    @Synchronized
    fun put(url: String, value: T) {
        map[key(url)] = Entry(value, clock())
        while (map.size > max) map.remove(map.keys.first())
    }

    @Synchronized
    fun clear() = map.clear()

    /**
     * Cached value, or the result of a run already in progress for the same key, or [load].
     * Only values accepted by [keep] are cached; errors are never cached.
     */
    fun getOrLoad(url: String, keep: (T) -> Boolean = { true }, waitMs: Long = 90_000, load: () -> T): T {
        get(url)?.let { return it }
        val k = key(url)
        val mine = Flight<T>()
        val running = flights.putIfAbsent(k, mine)
        if (running != null) {
            if (running.done.await(waitMs, TimeUnit.MILLISECONDS)) {
                running.value?.let { return it }
            }
            return load()
        }
        try {
            val v = load()
            mine.value = v
            if (keep(v)) put(url, v)
            return v
        } catch (t: Throwable) {
            mine.error = t
            throw t
        } finally {
            flights.remove(k, mine)
            mine.done.countDown()
        }
    }

    companion object {
        private val ytId = Regex("""^[A-Za-z0-9_-]{11}$""")

        /** One key per video: m.youtube.com/watch?v=X, youtu.be/X and /shorts/X are the same video. */
        fun key(url: String): String {
            val u = url.trim().substringBefore('#')
            val host = FilterEngine.hostOf(u)?.lowercase().orEmpty()
            val isYt = host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
            if (isYt) {
                val path = u.substringAfter("://").substringAfter('/', "").substringBefore('?')
                val query = u.substringAfter('?', "")
                val v = query.split('&').firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
                val id = when {
                    host == "youtu.be" -> path.substringBefore('/')
                    v != null -> v
                    else -> {
                        val seg = path.split('/')
                        val i = seg.indexOfFirst { it in setOf("shorts", "live", "embed", "v") }
                        if (i >= 0) seg.getOrNull(i + 1).orEmpty() else ""
                    }
                }
                if (ytId.matches(id)) return "yt:$id"
            }
            return u
        }
    }
}
