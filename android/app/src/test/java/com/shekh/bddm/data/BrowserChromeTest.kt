package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class BrowserChromeTest {
    private val hour = 60L * 60 * 1000
    private val day = 24 * hour
    private val now = 1_800_000_000_000L

    // ---- Settings choices (147 / 148) ----
    @Test fun optionsAreHourDayWeekNeverWithDayDefault() {
        assertEquals(listOf("1 hour", "1 day", "1 week", "Never"), AutoCleanAfter.values().map { it.label })
        assertEquals(AutoCleanAfter.DAY, AutoCleanAfter.DEFAULT)
        assertEquals(AutoCleanAfter.DAY, AutoCleanAfter.fromId(null))
        assertEquals(AutoCleanAfter.DAY, AutoCleanAfter.fromId("garbage"))
        assertEquals(AutoCleanAfter.WEEK, AutoCleanAfter.fromId("week"))
        assertEquals(AutoCleanAfter.NEVER, AutoCleanAfter.fromId("never"))
        assertEquals(hour, AutoCleanAfter.HOUR.millis)
        assertEquals(day, AutoCleanAfter.DAY.millis)
        assertEquals(7 * day, AutoCleanAfter.WEEK.millis)
    }

    @Test fun expiryBoundaries() {
        assertFalse(AutoCleanAfter.DAY.isExpired(now - day + 1, now))
        assertTrue(AutoCleanAfter.DAY.isExpired(now - day, now))
        assertFalse(AutoCleanAfter.NEVER.isExpired(0L, now))
    }

    // ---- 147 tabs ----
    private fun tabs() = listOf(
        TabAutoClose.Candidate("fresh", now - 10 * 60 * 1000),
        TabAutoClose.Candidate("twoHours", now - 2 * hour),
        TabAutoClose.Candidate("twoDays", now - 2 * day),
        TabAutoClose.Candidate("tenDays", now - 10 * day),
    )

    @Test fun tabsOlderThanTheLimitClose() {
        assertEquals(listOf("twoHours", "twoDays", "tenDays"), TabAutoClose.expired(tabs(), "fresh", now, AutoCleanAfter.HOUR))
        assertEquals(listOf("twoDays", "tenDays"), TabAutoClose.expired(tabs(), "fresh", now, AutoCleanAfter.DAY))
        assertEquals(listOf("tenDays"), TabAutoClose.expired(tabs(), "fresh", now, AutoCleanAfter.WEEK))
        assertEquals(emptyList<String>(), TabAutoClose.expired(tabs(), "fresh", now, AutoCleanAfter.NEVER))
    }

    @Test fun theActiveTabNeverCloses() {
        assertEquals(listOf("twoHours", "twoDays"), TabAutoClose.expired(tabs(), "tenDays", now, AutoCleanAfter.HOUR).filter { it != "fresh" })
        assertFalse("tenDays" in TabAutoClose.expired(tabs(), "tenDays", now, AutoCleanAfter.HOUR))
        assertTrue(TabAutoClose.expired(listOf(TabAutoClose.Candidate("only", 0L)), "only", now, AutoCleanAfter.HOUR).isEmpty())
    }

    // ---- 148 history ----
    private fun h(id: String, ageMs: Long) = HistoryEntry(id, id, "https://$id.com", now - ageMs)

    @Test fun historyOlderThanTheLimitIsDropped() {
        val list = listOf(h("a", 5 * 60 * 1000), h("b", 3 * hour), h("c", 3 * day), h("d", 30 * day))
        assertEquals(listOf("a"), HistoryAutoClear.prune(list, now, AutoCleanAfter.HOUR).map { it.id })
        assertEquals(listOf("a", "b"), HistoryAutoClear.prune(list, now, AutoCleanAfter.DAY).map { it.id })
        assertEquals(listOf("a", "b", "c"), HistoryAutoClear.prune(list, now, AutoCleanAfter.WEEK).map { it.id })
        assertEquals(list, HistoryAutoClear.prune(list, now, AutoCleanAfter.NEVER))
    }

    // ---- 145 bookmarks ----
    @Test fun bookmarkToggleAddsThenRemoves() {
        val (l1, on1) = BookmarkList.toggle(emptyList(), "Site", "https://a.com/", "1", now)
        assertTrue(on1); assertEquals(1, l1.size); assertTrue(BookmarkList.contains(l1, "https://a.com/"))
        val (l2, on2) = BookmarkList.toggle(l1, "Site", "https://b.com/", "2", now)
        assertTrue(on2); assertEquals(listOf("https://b.com/", "https://a.com/"), l2.map { it.url })
        val (l3, on3) = BookmarkList.toggle(l2, "x", "https://a.com/", "3", now)
        assertFalse(on3); assertEquals(listOf("https://b.com/"), l3.map { it.url })
    }

    @Test fun bookmarkEdgeCases() {
        val (l, on) = BookmarkList.toggle(emptyList(), "t", "", "1", now)
        assertFalse(on); assertTrue(l.isEmpty())
        assertEquals("https://a.com/", BookmarkList.toggle(emptyList(), "", "https://a.com/", "1", now).first[0].title)
        assertFalse(BookmarkList.contains(emptyList(), ""))
    }

    // ---- 144 address bar ----
    @Test fun addressShowsOnlyTheDomain() {
        assertEquals("pvstory.com", AddressDisplay.domain("https://www.pvstory.com/story/123?x=1#top"))
        assertEquals("example.org", AddressDisplay.domain("http://example.org:8080/a"))
        assertEquals("sub.site.co.uk", AddressDisplay.domain("https://Sub.Site.co.uk/"))
        assertEquals("", AddressDisplay.domain(""))
        assertEquals("", AddressDisplay.domain("about:blank"))
        assertTrue(AddressDisplay.isSecure("https://a.com"))
        assertFalse(AddressDisplay.isSecure("http://a.com"))
    }

    @Test fun homeIsTheSearchEngineFrontPage() {
        assertEquals("https://www.google.com/", AddressDisplay.homeUrl("https://www.google.com/search?q="))
        assertEquals("https://duckduckgo.com/", AddressDisplay.homeUrl("https://duckduckgo.com/?q="))
        assertEquals("https://www.google.com/", AddressDisplay.homeUrl(""))
    }

    // ---- 146 badge ----
    @Test fun badgeCountsWhatTheSheetShows() {
        assertEquals(0, CatcherBadge.count(emptyList()))
        val a = DetectedMedia("https://cdn.test/a.mp4", MediaKind.DIRECT, "A", "https://page.test/", "network", sizeBytes = 5_000_000)
        val b = DetectedMedia("https://cdn.test/b.mp4", MediaKind.DIRECT, "B", "https://page.test/", "network", sizeBytes = 6_000_000)
        assertEquals(2, CatcherBadge.count(listOf(a, b)))
        assertEquals("7", CatcherBadge.text(7))
        assertEquals("99+", CatcherBadge.text(120))
    }
}
