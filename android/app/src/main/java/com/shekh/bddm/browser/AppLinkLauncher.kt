package com.shekh.bddm.browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.shekh.bddm.data.AppLink
import com.shekh.bddm.data.AppLinkOutcome
import com.shekh.bddm.data.AppLinks

/** Item 197: starts an "Open in app" link. See [AppLinks] for why nothing is pre-checked with resolveActivity. */
object AppLinkLauncher {
    fun launch(act: Activity, link: AppLink): AppLinkOutcome =
        AppLinks.open(link, start = { startLink(act, it) }, openMarket = { startMarket(act, it) })

    private fun startLink(act: Activity, link: AppLink): Boolean {
        val intent = Intent(link.action)
        // Plain object building only: no component, no selector, no flags from the page. BROWSABLE is always required.
        if (link.uri != null) intent.data = Uri.parse(link.uri)
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        link.pkg?.let { intent.setPackage(it) }
        link.extras.forEach { (k, v) -> intent.putExtra(k, v) }
        if (link.requireNonBrowser) return startNonBrowser(act, intent)
        return startSafely(act, intent)
    }

    /**
     * Item 199: an https deep-link service link goes only to an installed app that claims it (Reddit claims
     * reddit.onelink.me), never to a browser, BDDM included. Android 11+ checks this itself with
     * FLAG_ACTIVITY_REQUIRE_NON_BROWSER; older versions can still see every installed app, so the candidates are
     * listed and browsers (apps that open any web page) are left out.
     */
    private fun startNonBrowser(act: Activity, intent: Intent): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            intent.addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER)
            return startSafely(act, intent)
        }
        return try {
            val pm = act.packageManager
            val browsers = pm.queryIntentActivities(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://bddm-browser-check.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE),
                PackageManager.MATCH_ALL,
            ).map { it.activityInfo.packageName }.toSet()
            val apps = pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo.packageName }
                .filter { it !in browsers && it != act.packageName }
                .distinct()
            if (apps.isEmpty()) return false
            if (apps.size == 1) intent.setPackage(apps[0])
            startSafely(act, intent)
        } catch (_: Exception) {
            false
        }
    }

    private fun startMarket(act: Activity, pkg: String): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppLinks.marketUri(pkg)))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage("com.android.vending")
        return startSafely(act, intent)
    }

    /** Direct start. ActivityNotFoundException is the only trustworthy "app not installed" signal on Android 11+. */
    private fun startSafely(act: Activity, intent: Intent): Boolean = try {
        act.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
