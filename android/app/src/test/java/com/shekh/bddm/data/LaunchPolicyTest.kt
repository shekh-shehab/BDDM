package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LaunchPolicyTest {
    private val launcher = setOf("android.intent.category.LAUNCHER")

    @Test fun homeIconForwardsFromMainToTheBrowser() {
        assertTrue(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = "android.intent.action.MAIN",
                categories = launcher,
            ),
        )
    }

    @Test fun notificationAndBrowserMenuStayOnDownloads() {
        // Notification and openDownloads start MainActivity by component, with no LAUNCHER category.
        assertFalse(LaunchPolicy.shouldForwardLauncherToBrowser(action = null, categories = emptySet()))
        assertFalse(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = "android.intent.action.MAIN",
                categories = emptySet(),
            ),
        )
        assertFalse(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = "android.intent.action.MAIN",
                categories = setOf("android.intent.category.DEFAULT"),
            ),
        )
    }

    @Test fun handoffWithAUrlIsNotTreatedAsAHomeTap() {
        assertFalse(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = "android.intent.action.MAIN",
                categories = launcher,
                url = "https://cdn.example.com/setup.bin",
                extraText = "https://cdn.example.com/setup.bin",
            ),
        )
        assertFalse(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = HandoffPolicy.ACTION_VIEW,
                categories = emptySet(),
                url = "https://cdn.example.com/film.mp4",
            ),
        )
    }

    @Test fun internalStartsAreNotForwarded() {
        assertFalse(
            LaunchPolicy.shouldForwardLauncherToBrowser(
                action = "android.intent.action.MAIN",
                categories = launcher,
                isInternalLaunch = true,
            ),
        )
    }

    @Test fun leavingDownloadsReturnsToTheBrowser() {
        assertEquals(LaunchPolicy.LeaveDownloads.FINISH, LaunchPolicy.leaveDownloads(isTaskRoot = false))
        assertEquals(LaunchPolicy.LeaveDownloads.START_BROWSER, LaunchPolicy.leaveDownloads(isTaskRoot = true))
    }

    @Test fun openingDownloadsFromTheBrowserStaysInTheSameTask() {
        assertFalse(LaunchPolicy.openDownloadsFromBrowserUsesNewTask())
    }

    @Test fun menuLabelsArePlainEnglishDownloads() {
        assertEquals("Downloads", LaunchPolicy.MENU_DOWNLOADS)
        assertEquals("Open Downloads", LaunchPolicy.MENU_OPEN_DOWNLOADS)
    }

    @Test fun homeTapIsStillNotAHandoff() {
        assertEquals(
            HandoffPolicy.Route.None,
            HandoffPolicy.route(
                action = "android.intent.action.MAIN",
                url = null,
                mime = null,
                categories = launcher,
            ),
        )
        assertFalse(
            HandoffPolicy.isExplicitComponentHandoff(
                action = "android.intent.action.MAIN",
                url = null,
                categories = launcher,
            ),
        )
    }

    @Test fun launcherOnTheBrowserIsNotAHandoff() {
        // After item 119 the home icon starts BrowserActivity (MAIN + LAUNCHER).
        assertFalse(
            HandoffPolicy.isExplicitComponentHandoff(
                action = "android.intent.action.MAIN",
                url = null,
                categories = launcher,
            ),
        )
        assertFalse(
            HandoffPolicy.shouldConfirmFromBrowser(
                action = "android.intent.action.MAIN",
                url = null,
                mime = null,
                isInternalLaunch = false,
                categories = launcher,
            ),
        )
    }

    @Test fun manifestMakesTheBrowserTheLauncherAndKeepsHandoffOnShare() {
        val text = manifest()
        val main = activityBlock(text, ".MainActivity")
        val browser = activityBlock(text, ".browser.BrowserActivity")
        val share = activityBlock(text, ".ShareActivity")

        assertTrue("BrowserActivity must be the home-screen activity", hasLauncherFilter(browser))
        assertFalse("MainActivity must no longer be the home-screen activity", hasLauncherFilter(main))
        assertTrue(browser.contains("android.intent.category.APP_BROWSER"))
        assertTrue(browser.contains("android.intent.action.WEB_SEARCH"))
        assertTrue(share.contains("android.intent.action.SEND"))
        assertTrue(share.contains("android.intent.action.VIEW"))
        assertTrue(share.contains("android.intent.action.DOWNLOAD"))
        assertFalse("ShareActivity must not steal the launcher icon", hasLauncherFilter(share))
        assertTrue(main.contains("android:exported=\"true\""))
        assertTrue(
            "MainActivity must not be singleTask, or opening Downloads would start a new task and Back would not return to the browser",
            !main.contains("singleTask"),
        )
        assertTrue(main.contains("singleTop"))
        assertTrue(main.contains("android:parentActivityName=\".browser.BrowserActivity\""))
        assertTrue(browser.contains("singleTask"))
    }

    private fun manifest(): String {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
            File("android/app/src/main/AndroidManifest.xml"),
        )
        return candidates.first { it.isFile }.readText()
    }

    private fun activityBlock(manifest: String, name: String): String {
        val start = manifest.indexOf("android:name=\"$name\"")
        assertTrue("missing activity $name", start >= 0)
        val from = manifest.lastIndexOf("<activity", start)
        val end = manifest.indexOf("</activity>", start)
        return manifest.substring(from, end)
    }

    private fun hasLauncherFilter(block: String): Boolean =
        Regex("<intent-filter[\\s\\S]*?android.intent.action.MAIN[\\s\\S]*?android.intent.category.LAUNCHER[\\s\\S]*?</intent-filter>")
            .containsMatchIn(block)
}
