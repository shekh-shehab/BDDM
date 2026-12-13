package com.shekh.bddm.browser

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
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
        return startSafely(act, intent)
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
