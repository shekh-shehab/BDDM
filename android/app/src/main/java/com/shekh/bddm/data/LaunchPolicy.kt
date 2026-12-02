package com.shekh.bddm.data

/**
 * Item 119: tapping the BDDM icon opens the in-app browser. The downloads list
 * is still reached from the browser menu, a notification, or any other start
 * that already points at MainActivity. Handoff / share routing is unchanged.
 */
object LaunchPolicy {
    const val MENU_DOWNLOADS = "Downloads"
    const val MENU_OPEN_DOWNLOADS = "Open Downloads"

    /** Item 149: sent by the launcher entry so the browser opens a new tab with the address bar focused. */
    const val EXTRA_NEW_TAB = "com.shekh.bddm.NEW_TAB"

    enum class LauncherRoute { NewTab, Popup, Browser }

    /**
     * Item 149: where an intent that reached the home-screen icon entry goes.
     * A plain icon tap (MAIN + LAUNCHER, no link) always opens a new tab. A link or file handed
     * over through the same entry (Vivaldi / Kiwi) still goes to the confirm popup or the browser,
     * exactly as before.
     */
    fun launcherRoute(
        action: String?,
        categories: Set<String> = emptySet(),
        url: String? = null,
        mime: String? = null,
        extraText: String? = null,
        extras: Map<String, String> = emptyMap(),
        scheme: String? = null,
        isInternalLaunch: Boolean = false,
    ): LauncherRoute {
        if (HandoffPolicy.isPlainLauncherTap(action, url, extraText, extras, categories, scheme)) return LauncherRoute.NewTab
        if (HandoffPolicy.isExplicitComponentHandoff(action, url, mime, isInternalLaunch, extras, categories, scheme, extraText)) return LauncherRoute.Popup
        return when (HandoffPolicy.route(action, url, mime, isInternalLaunch, extras, categories, scheme, extraText)) {
            HandoffPolicy.Route.Popup -> LauncherRoute.Popup
            HandoffPolicy.Route.Browser -> LauncherRoute.Browser
            HandoffPolicy.Route.None -> LauncherRoute.NewTab
        }
    }

    enum class NewTabAction { ReuseBlank, Add }

    /** Item 149: tapping the icon again must not pile up empty tabs. A blank normal tab is reused; every other tab stays open. */
    fun newTabFor(currentUrl: String?, currentIsIncognito: Boolean): NewTabAction =
        if (!currentIsIncognito && currentUrl != null && currentUrl.isBlank()) NewTabAction.ReuseBlank else NewTabAction.Add

    enum class LeaveDownloads { FINISH, START_BROWSER }

    /**
     * True when MainActivity was started as the home-screen icon (for example an
     * old shortcut that still names this activity). Those launches must open the
     * browser. A notification, the browser's Downloads menu, and a Vivaldi-style
     * handoff with a URL must not take this path.
     */
    fun shouldForwardLauncherToBrowser(
        action: String?,
        categories: Set<String> = emptySet(),
        url: String? = null,
        extraText: String? = null,
        extras: Map<String, String> = emptyMap(),
        scheme: String? = null,
        isInternalLaunch: Boolean = false,
    ): Boolean {
        if (isInternalLaunch) return false
        if (!categories.any { it.equals("android.intent.category.LAUNCHER", true) }) return false
        return HandoffPolicy.isPlainLauncherTap(action, url, extraText, extras, categories, scheme)
    }

    /**
     * The Downloads screen's Browser tab and system Back: if Downloads is sitting
     * on top of the browser, just leave it. If it is the task root (notification
     * on a cold start without a parent, or an old shortcut), start the browser
     * so the user is not dumped to the home screen with no way back in.
     */
    fun leaveDownloads(isTaskRoot: Boolean): LeaveDownloads =
        if (isTaskRoot) LeaveDownloads.START_BROWSER else LeaveDownloads.FINISH

    /** Open Downloads in the same task as the browser so Back returns to it. */
    fun openDownloadsFromBrowserUsesNewTask(): Boolean = false
}
