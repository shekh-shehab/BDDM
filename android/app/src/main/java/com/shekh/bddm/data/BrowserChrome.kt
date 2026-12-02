package com.shekh.bddm.data

import java.net.URI

/**
 * Items 144-148: pure logic for the browser's new top bar, bottom bar, tab and
 * history auto-clean. Kept free of Android classes so it can be unit tested.
 */

/** Time choices shared by "close unused tabs" (147) and "clear history" (148). */
enum class AutoCleanAfter(val id: String, val label: String, val millis: Long) {
    HOUR("hour", "1 hour", 60L * 60 * 1000),
    DAY("day", "1 day", 24L * 60 * 60 * 1000),
    WEEK("week", "1 week", 7L * 24 * 60 * 60 * 1000),
    NEVER("never", "Never", 0L);

    companion object {
        val DEFAULT = DAY
        fun fromId(id: String?): AutoCleanAfter = values().firstOrNull { it.id == id } ?: DEFAULT
    }

    /** True when something last used at [lastUsed] is now past the limit. */
    fun isExpired(lastUsed: Long, now: Long): Boolean = this != NEVER && now - lastUsed >= millis
}

/** Item 147: which tabs close for not being used. The active tab is never one of them. */
object TabAutoClose {
    data class Candidate(val id: String, val lastUsed: Long)

    fun expired(tabs: List<Candidate>, activeId: String?, now: Long, after: AutoCleanAfter): List<String> =
        tabs.filter { it.id != activeId && after.isExpired(it.lastUsed, now) }.map { it.id }
}

/** Item 148: history entries older than the chosen time are dropped. Bookmarks are not involved. */
object HistoryAutoClear {
    fun prune(entries: List<HistoryEntry>, now: Long, after: AutoCleanAfter): List<HistoryEntry> =
        entries.filter { !after.isExpired(it.at, now) }
}

/** Item 145: simple bookmark list helpers. */
object BookmarkList {
    fun contains(list: List<Bookmark>, url: String): Boolean = url.isNotBlank() && list.any { it.url == url }

    /** Adds the page when missing, removes it when present. Returns the new list and whether it is now bookmarked. */
    fun toggle(list: List<Bookmark>, title: String, url: String, id: String, now: Long): Pair<List<Bookmark>, Boolean> {
        if (url.isBlank()) return list to false
        return if (contains(list, url)) list.filter { it.url != url } to false
        else (listOf(Bookmark(id, title.ifBlank { url }, url, now)) + list) to true
    }
}

object AddressDisplay {
    /** "https://www.pvstory.com/a/b?x=1" -> "pvstory.com". Empty for blank / about: pages. */
    fun domain(url: String): String {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return ""
        val host = try { URI(u).host } catch (_: Exception) { null } ?: u.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':')
        return host.removePrefix("www.").lowercase()
    }

    fun isSecure(url: String) = url.trim().startsWith("https://", true)

    /** The Home button: the front page of the chosen search engine ("https://www.google.com/search?q=" -> "https://www.google.com/"). */
    fun homeUrl(searchEngine: String): String {
        val u = searchEngine.trim()
        val scheme = if (u.startsWith("http://", true)) "http://" else "https://"
        val host = u.substringAfter("://", "").substringBefore('/').substringBefore('?')
        return if (host.isBlank()) "https://www.google.com/" else "$scheme$host/"
    }
}

/** Item 146: the number on the download-catcher icon. */
object CatcherBadge {
    /** What the user sees in "Found on this page", not the raw request count. */
    fun count(items: List<DetectedMedia>): Int =
        if (items.isEmpty()) 0 else MediaGrouping.group(items, hideSmall = true).size

    fun text(n: Int): String = if (n > 99) "99+" else n.toString()
}
