package com.shekh.bddm.data

/**
 * Item 177: which page a detected item belongs to. Pure so it can be unit tested.
 *
 * A real log showed two video-to-video navigations where no main-frame request reached the app, so the list
 * was never cleared: onPageStarted moved the tab address first, then doUpdateVisitedHistory saw "same page".
 */
object PageScope {
    /** What the detector remembers about one tab: its current page and the pages it already left. */
    class State {
        var current: String = ""
        val left = ArrayDeque<String>()
    }

    private const val MAX_LEFT = 12

    /** Address without the fragment, with a lower-case host and no trailing slash; blank if not a web address. */
    fun normalize(url: String): String {
        val u = url.trim().substringBefore('#')
        if (!(u.startsWith("http://", true) || u.startsWith("https://", true))) return ""
        val schemeEnd = u.indexOf("://") + 3
        val pathStart = u.indexOf('/', schemeEnd).let { if (it < 0) u.length else it }
        val head = u.substring(0, pathStart).lowercase()
        val rest = u.substring(pathStart)
        return (head + rest).trimEnd('/')
    }

    /** "https://site.com/" cannot be told apart from an origin-only Referer, so it never marks a page as left. */
    private fun isOriginOnly(n: String): Boolean {
        val schemeEnd = n.indexOf("://") + 3
        return n.indexOf('/', schemeEnd) < 0 && !n.contains('?')
    }

    fun enter(st: State, n: String) {
        if (st.current.isNotEmpty() && !isOriginOnly(st.current)) {
            st.left.remove(st.current)
            st.left.addLast(st.current)
            while (st.left.size > MAX_LEFT) st.left.removeFirst()
        }
        st.left.remove(n)
        st.current = n
    }

    fun isLeft(st: State?, url: String): Boolean {
        if (st == null) return false
        val n = normalize(url)
        return n.isNotEmpty() && n != st.current && st.left.contains(n)
    }

    /** True if the item is tied to [page] by the page it was requested from or by its player frame. */
    fun belongsTo(page: String, m: DetectedMedia): Boolean =
        normalize(m.pageUrl) == page || normalize(m.frameUrl) == page

    /**
     * A hit that names a page the tab already left (and not the current one) is a late hit from the old page.
     * The tab address on the item is not used: late hits are stamped with the tab's new address.
     */
    fun isFromLeftPage(st: State?, m: DetectedMedia): Boolean {
        if (st == null || st.current.isEmpty()) return false
        if (belongsTo(st.current, m)) return false
        return isLeft(st, m.pageUrl) || isLeft(st, m.frameUrl)
    }
}
