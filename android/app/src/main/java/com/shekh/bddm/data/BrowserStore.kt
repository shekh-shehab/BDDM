package com.shekh.bddm.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class TabState(
    val id: String = UUID.randomUUID().toString(),
    var title: String = "New tab",
    var url: String = "",
    var incognito: Boolean = false,
    var lastUsed: Long = System.currentTimeMillis(),
    var blocked: Int = 0,
    /** Tab that opened this one via window.open / target=_blank. Not persisted. */
    var openerId: String? = null,
    /** True when this tab was created as a popup, not by the user opening a new tab. */
    var openedAsPopup: Boolean = false,
    /** True after a real web page finished loading in this tab. */
    var hasRealContent: Boolean = false,
    /** True when the user typed or followed a link inside this tab after it opened. */
    var userNavigated: Boolean = false,
    /** True when the main document was turned into a download instead of a page. */
    var mainFrameBecameDownload: Boolean = false,
    /** Item 206: this tab shows websites as the desktop site. */
    var desktopMode: Boolean = false,
)

data class Bookmark(val id: String, val title: String, val url: String, val added: Long)
data class HistoryEntry(val id: String, val title: String, val url: String, val at: Long)

class BrowserStore(ctx: Context, private val prefs: Prefs) {
    private val sp = ctx.getSharedPreferences("bddm_browser", Context.MODE_PRIVATE)
    var tabs: MutableList<TabState> = loadTabs()
        private set

    fun currentIndex(): Int = sp.getInt("current", 0).coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
    fun setCurrent(i: Int) { sp.edit().putInt("current", i).apply() }

    fun addTab(incognito: Boolean = false, url: String = "", openerId: String? = null, openedAsPopup: Boolean = false): TabState {
        tabs.getOrNull(currentIndex())?.lastUsed = System.currentTimeMillis() // leaving it now (item 147)
        val t = TabState(
            incognito = incognito,
            url = url,
            title = if (incognito) "Incognito" else "New tab",
            openerId = openerId,
            openedAsPopup = openedAsPopup,
        )
        tabs.add(t)
        setCurrent(tabs.lastIndex)
        saveTabs()
        return t
    }

    fun closeTab(id: String, selectId: String? = null) {
        val currentId = tabs.getOrNull(currentIndex())?.id
        tabs.removeAll { it.id == id }
        if (tabs.isEmpty()) addTab()
        val next = DownloadTabPolicy.tabToShowAfterClose(tabs.map { it.id }, currentId, id, selectId)
            ?: tabs.last().id
        val i = tabs.indexOfFirst { it.id == next }.coerceAtLeast(0)
        setCurrent(i)
        tabs.getOrNull(i)?.lastUsed = System.currentTimeMillis()
        saveTabs()
    }

    /** The user switched tabs: the one left and the one shown both count as used now (item 147). */
    fun activate(i: Int) {
        val now = System.currentTimeMillis()
        tabs.getOrNull(currentIndex())?.lastUsed = now
        tabs.getOrNull(i)?.lastUsed = now
        setCurrent(i)
        saveTabs()
    }

    /** Stamp the tab being looked at (called when the browser leaves the screen). */
    fun touchCurrent() {
        tabs.getOrNull(currentIndex())?.let { touch(it) }
    }

    fun closeAll(incognitoOnly: Boolean? = null) {
        tabs = when (incognitoOnly) {
            true -> tabs.filter { !it.incognito }.toMutableList()
            false -> tabs.filter { it.incognito }.toMutableList()
            null -> mutableListOf()
        }
        if (tabs.isEmpty()) addTab(incognito = incognitoOnly == true)
        setCurrent(tabs.lastIndex)
        saveTabs()
    }

    fun closeOthers(keepId: String) {
        tabs = tabs.filter { it.id == keepId }.toMutableList()
        if (tabs.isEmpty()) addTab()
        setCurrent(0)
        saveTabs()
    }

    fun touch(tab: TabState) {
        tab.lastUsed = System.currentTimeMillis()
        saveTabs()
    }

    /**
     * Item 147: close tabs not used for the time chosen in Settings. The active tab is
     * never closed. Returns the ids that were closed so the caller can free their views.
     */
    fun closeExpiredTabs(now: Long = System.currentTimeMillis()): List<String> {
        val after = prefs.tabAutoClose
        if (after == AutoCleanAfter.NEVER) return emptyList()
        val activeId = tabs.getOrNull(currentIndex())?.id
        val gone = TabAutoClose.expired(tabs.map { TabAutoClose.Candidate(it.id, it.lastUsed) }, activeId, now, after)
        if (gone.isEmpty()) return emptyList()
        tabs = tabs.filter { it.id !in gone }.toMutableList()
        if (tabs.isEmpty()) addTab()
        setCurrent(tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0))
        saveTabs()
        return gone
    }

    /** Item 148: drop history older than the time chosen in Settings. Bookmarks and downloads are untouched. */
    fun clearExpiredHistory(now: Long = System.currentTimeMillis()): Int {
        val after = prefs.historyAutoClear
        if (after == AutoCleanAfter.NEVER) return 0
        val all = history()
        val kept = HistoryAutoClear.prune(all, now, after)
        if (kept.size == all.size) return 0
        writeArray("history", kept.map { o ->
            JSONObject().put("id", o.id).put("title", o.title).put("url", o.url).put("at", o.at)
        })
        return all.size - kept.size
    }

    fun isBookmarked(url: String): Boolean = BookmarkList.contains(bookmarks(), url)

    /** Adds or removes the page. Returns true when it is now bookmarked. */
    fun toggleBookmark(title: String, url: String): Boolean {
        val (list, on) = BookmarkList.toggle(bookmarks(), title, url, UUID.randomUUID().toString(), System.currentTimeMillis())
        writeArray("bookmarks", list.map { o ->
            JSONObject().put("id", o.id).put("title", o.title).put("url", o.url).put("added", o.added)
        })
        return on
    }

    fun bookmarks(): List<Bookmark> = readArray("bookmarks") { o ->
        Bookmark(o.getString("id"), o.optString("title"), o.getString("url"), o.optLong("added"))
    }

    fun addBookmark(title: String, url: String) {
        val list = bookmarks().toMutableList()
        if (list.any { it.url == url }) return
        list.add(0, Bookmark(UUID.randomUUID().toString(), title.ifBlank { url }, url, System.currentTimeMillis()))
        writeArray("bookmarks", list.map { o ->
            JSONObject().put("id", o.id).put("title", o.title).put("url", o.url).put("added", o.added)
        })
    }

    fun removeBookmark(id: String) {
        writeArray("bookmarks", bookmarks().filter { it.id != id }.map { o ->
            JSONObject().put("id", o.id).put("title", o.title).put("url", o.url).put("added", o.added)
        })
    }

    fun history(): List<HistoryEntry> = readArray("history") { o ->
        HistoryEntry(o.getString("id"), o.optString("title"), o.getString("url"), o.optLong("at"))
    }

    fun addHistory(title: String, url: String) {
        if (url.isBlank()) return
        val list = history().toMutableList()
        list.removeAll { it.url == url }
        list.add(0, HistoryEntry(UUID.randomUUID().toString(), title.ifBlank { url }, url, System.currentTimeMillis()))
        writeArray("history", list.take(500).map { o ->
            JSONObject().put("id", o.id).put("title", o.title).put("url", o.url).put("at", o.at)
        })
    }

    fun clearHistory() { sp.edit().putString("history", "[]").apply() }

    private fun loadTabs(): MutableList<TabState> {
        val list = readArray("tabs") { o ->
            TabState(
                id = o.getString("id"),
                title = o.optString("title"),
                url = o.optString("url"),
                incognito = o.optBoolean("incognito"),
                lastUsed = o.optLong("lastUsed", System.currentTimeMillis()),
                desktopMode = o.optBoolean("desktopMode"),
            )
        }.toMutableList()
        if (list.isEmpty()) list.add(TabState())
        return list
    }

    fun saveTabs() {
        writeArray("tabs", tabs.filter { !it.incognito }.map { t ->
            JSONObject().put("id", t.id).put("title", t.title).put("url", t.url)
                .put("incognito", false).put("lastUsed", t.lastUsed).put("desktopMode", t.desktopMode)
        })
    }

    private fun <T> readArray(key: String, map: (JSONObject) -> T): List<T> {
        return try {
            val a = JSONArray(sp.getString(key, "[]"))
            (0 until a.length()).map { map(a.getJSONObject(it)) }
        } catch (_: Exception) { emptyList() }
    }

    private fun writeArray(key: String, items: List<JSONObject>) {
        val a = JSONArray()
        items.forEach { a.put(it) }
        sp.edit().putString(key, a.toString()).apply()
    }
}
