package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class UrlsTest {
    @Test
    fun extractsFirstHttpUrl() {
        assertEquals("https://youtu.be/abc", extractUrl("watch this https://youtu.be/abc please"))
        assertEquals("http://cdn.example/v.mp4", extractUrl("http://cdn.example/v.mp4."))
        assertNull(extractUrl("no link here"))
    }

    @Test
    fun extractUrlStillIgnoresMagnets() {
        assertNull(extractUrl("magnet:?xt=urn:btih:abc"))
        assertNull(extractUrl("  MAGNET:?xt=urn:btih:0123456789abcdef  "))
    }

    @Test
    fun extractsMagnetFromText() {
        val m = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"
        assertEquals(m, extractMagnet(m))
        assertEquals(m, extractMagnet("  check this $m please  "))
        assertEquals(m, extractMagnet("$m."))
        assertEquals(m, extractMagnet("MAGNET:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"))
        assertNull(extractMagnet("no link here"))
        assertNull(extractMagnet("https://example.com/file.zip"))
    }

    @Test
    fun magnetWithHttpTrackerIsNotSplit() {
        val m = "magnet:?xt=urn:btih:abc&dn=Movie&tr=https://tracker.example/announce"
        assertEquals(m, extractMagnet(m))
        assertEquals(m, extractUrlOrMagnet(m))
        assertEquals(m, extractUrlOrMagnet("  $m  "))
        // extractUrl still finds the tracker if called alone
        assertEquals("https://tracker.example/announce", extractUrl(m))
    }

    @Test
    fun extractUrlOrMagnetPrefersHttpWhenBothAreSeparate() {
        assertEquals(
            "https://example.com/a",
            extractUrlOrMagnet("see https://example.com/a and magnet:?xt=urn:btih:abc"),
        )
        assertEquals("https://youtu.be/abc", extractUrlOrMagnet("watch https://youtu.be/abc"))
        assertEquals("magnet:?xt=urn:btih:abc", extractUrlOrMagnet("magnet:?xt=urn:btih:abc"))
        assertNull(extractUrlOrMagnet("no link here"))
    }

    @Test
    fun isMagnetDetectsScheme() {
        assertTrue(isMagnet("magnet:?xt=urn:btih:abc"))
        assertTrue(isMagnet("  MAGNET:?xt=urn:btih:abc  "))
        assertFalse(isMagnet("https://example.com"))
        assertFalse(isMagnet("not a link"))
    }
}
