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

    @Test fun manifestLauncherEntryIsLaunchActivityAndHandoffStaysOnShare() {
        val text = manifest()
        val main = activityBlock(text, ".MainActivity")
        val browser = activityBlock(text, ".browser.BrowserActivity")
        val share = activityBlock(text, ".ShareActivity")
        val launch = activityBlock(text, ".LaunchActivity")

        assertTrue("LaunchActivity must be the home-screen activity", hasLauncherFilter(launch))
        assertFalse("BrowserActivity must not be the launcher (it would just resume on a tap)", hasLauncherFilter(browser))
        assertFalse(hasLauncherFilter(main))
        assertFalse(hasLauncherFilter(share))
        // Each tap must start a fresh instance in its own task that never shows in Recents.
        assertTrue(launch.contains("android:excludeFromRecents=\"true\""))
        assertTrue(launch.contains("android:noHistory=\"true\""))
        assertTrue(launch.contains("android:taskAffinity=\"com.shekh.bddm.launch\""))
        assertTrue(launch.contains("android:launchMode=\"standard\""))
        assertEquals(1, Regex("android.intent.category.LAUNCHER").findAll(text).count())
        assertTrue(browser.contains("android.intent.category.APP_BROWSER"))
        assertTrue(browser.contains("android.intent.action.WEB_SEARCH"))
        assertTrue(browser.contains("singleTask"))
        assertFalse("BrowserActivity keeps the app's default affinity", browser.contains("taskAffinity"))
        assertTrue(share.contains("android.intent.action.SEND"))
        assertTrue(share.contains("android.intent.action.VIEW"))
        assertTrue(share.contains("android.intent.action.DOWNLOAD"))
        assertTrue(main.contains("singleTop"))
        assertFalse(main.contains("singleTask"))
        assertTrue(main.contains("android:parentActivityName=\".browser.BrowserActivity\""))
    }

    // ---- item 149 ----
    @Test fun everyPlainIconTapOpensANewTab() {
        assertEquals(
            LaunchPolicy.LauncherRoute.NewTab,
            LaunchPolicy.launcherRoute(action = "android.intent.action.MAIN", categories = launcher),
        )
        // Same answer on the second, third ... tap: the policy has no memory.
        repeat(3) {
            assertEquals(
                LaunchPolicy.LauncherRoute.NewTab,
                LaunchPolicy.launcherRoute(action = "android.intent.action.MAIN", categories = launcher),
            )
        }
    }

    @Test fun linksHandedThroughTheIconEntryStillGoToThePopup() {
        val u = "https://cdn.example.com/setup.bin"
        assertEquals(
            LaunchPolicy.LauncherRoute.Popup,
            LaunchPolicy.launcherRoute("android.intent.action.MAIN", launcher, url = u, extraText = u),
        )
        assertEquals(
            LaunchPolicy.LauncherRoute.Popup,
            LaunchPolicy.launcherRoute(
                HandoffPolicy.ACTION_VIEW, emptySet(), url = "https://fr2.anon-viewer.com/get?id=1",
                extras = mapOf("com.android.extra.filename" to "a.mp4"),
            ),
        )
        assertEquals(
            LaunchPolicy.LauncherRoute.Popup,
            LaunchPolicy.launcherRoute(HandoffPolicy.ACTION_SEND, emptySet(), extraText = u),
        )
    }

    @Test fun notificationAndShareAreNotLauncherTaps() {
        // A notification starts MainActivity (not this entry) with no LAUNCHER category: never a new tab.
        assertFalse(LaunchPolicy.shouldForwardLauncherToBrowser(action = null, categories = emptySet()))
        // The notification's parent stack is MAIN + LAUNCHER on BrowserActivity; BrowserActivity only
        // opens a tab for the explicit extra, which only LaunchActivity / the old-shortcut forward send.
        assertEquals("com.shekh.bddm.NEW_TAB", LaunchPolicy.EXTRA_NEW_TAB)
    }

    @Test fun newTabReusesABlankTabButNeverTouchesOthers() {
        assertEquals(LaunchPolicy.NewTabAction.ReuseBlank, LaunchPolicy.newTabFor("", false))
        assertEquals(LaunchPolicy.NewTabAction.ReuseBlank, LaunchPolicy.newTabFor("  ", false))
        assertEquals(LaunchPolicy.NewTabAction.Add, LaunchPolicy.newTabFor("https://a.com/", false))
        assertEquals(LaunchPolicy.NewTabAction.Add, LaunchPolicy.newTabFor("", true))
        assertEquals(LaunchPolicy.NewTabAction.Add, LaunchPolicy.newTabFor(null, false))
    }

    @Test fun sourceHooksUpTheNewTabRequest() {
        val root = listOf(File("src/main/java"), File("app/src/main/java"), File("android/app/src/main/java")).first { it.isDirectory }
        val browser = File(root, "com/shekh/bddm/browser/BrowserActivity.kt").readText()
        val launch = File(root, "com/shekh/bddm/LaunchActivity.kt").readText()
        // Both a cold start and a running browser (onNewIntent) must honour the request.
        assertTrue(browser.contains("if (savedInstanceState == null) consumeNewTabRequest()"))
        assertTrue(Regex("onNewIntent[\\s\\S]*?consumeNewTabRequest\\(\\)").containsMatchIn(browser))
        assertTrue(browser.contains("editing = true"))
        // Item 187: the icon entry no longer opens a new tab on every tap (see Item187Test).
        assertFalse(launch.contains("LaunchPolicy.EXTRA_NEW_TAB"))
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
