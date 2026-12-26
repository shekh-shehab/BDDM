package com.shekh.bddm.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Item 213: the download catcher count badge in the browser address bar must not be clipped. */
class Item213Test {
    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/shekh/bddm/$rel"),
            File("app/src/main/java/com/shekh/bddm/$rel"),
            File("android/app/src/main/java/com/shekh/bddm/$rel"),
        )
        return candidates.first { it.exists() }.readText()
    }

    private fun catcherBlock(): String {
        val s = source("browser/BrowserActivity.kt")
        val start = s.indexOf("// Item 146: BDDM's own download catcher")
        assertTrue("catcher block not found", start >= 0)
        val end = s.indexOf("Box(Modifier.weight(1f))", start)
        assertTrue(end > start)
        return s.substring(start, end)
    }

    @Test
    fun outerCatcherBoxIsNotClipped() {
        val b = catcherBlock()
        val outer = b.substring(b.indexOf("Box("), b.indexOf(") {"))
        assertFalse("outer catcher box must not clip the badge", outer.contains("clip("))
        assertTrue(outer.contains("onCatcherTap()"))
    }

    @Test
    fun badgeIsSiblingOfTheClippedCircleAndNotOffsetOutside() {
        val b = catcherBlock()
        val badgeAt = b.indexOf("CatcherBadge.text(badge)")
        assertTrue(badgeAt > 0)
        // The circle clip belongs to the inner button, which is declared before the badge.
        val clipAt = b.indexOf(".clip(CircleShape)")
        assertTrue(clipAt in 1 until badgeAt)
        // The inner circle box is closed before the badge is placed.
        val innerClose = b.indexOf("if (badge > 0 && !probing)")
        assertTrue(innerClose in clipAt until badgeAt)
        assertFalse("badge must not be pushed outside its container", b.contains("offset("))
        assertTrue(b.contains("align(Alignment.TopEnd)"))
        assertTrue(b.contains("defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)"))
    }

    @Test
    fun addressBarPillIsTallEnoughForTheCatcher() {
        val s = source("browser/BrowserActivity.kt")
        assertTrue(s.contains(".height(48.dp)"))
        assertTrue(catcherBlock().contains("Modifier.size(40.dp).clickable"))
    }

    @Test
    fun badgeTextStillFormatsCounts() {
        assertTrue(CatcherBadge.text(3) == "3")
        assertTrue(CatcherBadge.text(120) == "99+")
    }
}
