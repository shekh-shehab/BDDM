package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Item187Test {
    private fun src(rel: String): String {
        val root = listOf(File("src/main/java"), File("app/src/main/java"), File("android/app/src/main/java")).first { it.isDirectory }
        return File(root, rel).readText()
    }

    @Test fun iconTapAfterFullCloseOpensTheStartPage() {
        assertEquals(LaunchPolicy.IconTap.StartPage, LaunchPolicy.iconTap(screensCreatedInProcess = 0))
    }

    @Test fun iconTapWhileTheAppIsRunningResumes() {
        assertEquals(LaunchPolicy.IconTap.Resume, LaunchPolicy.iconTap(screensCreatedInProcess = 1))
        assertEquals(LaunchPolicy.IconTap.Resume, LaunchPolicy.iconTap(screensCreatedInProcess = 5))
    }

    @Test fun startPageKeepsTheCurrentTabWhenItIsBlank() {
        assertEquals(0, LaunchPolicy.startPageTab(listOf("", "https://a.com/"), listOf(false, false), current = 0))
        assertEquals(1, LaunchPolicy.startPageTab(listOf("https://a.com/", "about:blank"), listOf(false, false), current = 1))
    }

    @Test fun startPageReusesAnOpenBlankTabInsteadOfAddingOne() {
        assertEquals(2, LaunchPolicy.startPageTab(listOf("https://a.com/", "https://b.com/", ""), listOf(false, false, false), current = 0))
    }

    @Test fun startPageAddsABlankTabWhenEveryTabHasAPage() {
        assertEquals(-1, LaunchPolicy.startPageTab(listOf("https://a.com/", "https://b.com/"), listOf(false, false), current = 1))
    }

    @Test fun startPageNeverPicksAnIncognitoTab() {
        assertEquals(-1, LaunchPolicy.startPageTab(listOf("https://a.com/", ""), listOf(false, true), current = 0))
        assertEquals(2, LaunchPolicy.startPageTab(listOf("", "https://a.com/", ""), listOf(true, false, false), current = 1))
    }

    @Test fun startPageWithNoTabsAddsOne() {
        assertEquals(-1, LaunchPolicy.startPageTab(emptyList(), emptyList(), current = 0))
    }

    @Test fun launcherEntryUsesItem187AndLinksAreUnchanged() {
        val launch = src("com/shekh/bddm/LaunchActivity.kt")
        assertFalse("the icon no longer always opens a new tab", launch.contains("LaunchPolicy.EXTRA_NEW_TAB"))
        assertTrue(launch.contains("LaunchPolicy.iconTap(screens)"))
        assertTrue(launch.contains("LaunchPolicy.EXTRA_START_PAGE"))
        assertTrue(launch.contains("moveToFront()"))
        assertTrue(launch.contains("LaunchPolicy.LauncherRoute.Popup -> forward(ShareActivity::class.java, src, internal = false)"))
        assertTrue(launch.contains("LaunchPolicy.LauncherRoute.Browser -> forward(BrowserActivity::class.java, src, internal = true)"))
    }

    @Test fun browserAppliesStartPageEvenWithRestoredState() {
        val browser = src("com/shekh/bddm/browser/BrowserActivity.kt")
        val fn = browser.substring(browser.indexOf("private fun consumeStartPageRequest()"))
            .let { it.substring(0, it.indexOf("\n    }\n")) }
        assertFalse("savedInstanceState must not skip the start page", fn.contains("savedInstanceState"))
        assertTrue(fn.contains("FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY"))
        assertTrue("a link must still open", fn.contains("dataString"))
        assertFalse("saved tabs are never closed", fn.contains("closeTab") || fn.contains("closeAll"))
        // The counter is bumped after the start-page decision, and only when the browser really shows.
        val create = browser.substring(browser.indexOf("override fun onCreate"))
            .let { it.substring(0, it.indexOf("setContent { BrowserRoot(this) }")) }
        assertTrue(create.indexOf("consumeStartPageRequest()") < create.indexOf("screensCreatedInProcess.incrementAndGet()"))
        assertTrue(create.indexOf("redirectHandoffIfNeeded(intent, fromCreate = true)) return") < create.indexOf("screensCreatedInProcess.incrementAndGet()"))
    }
}
