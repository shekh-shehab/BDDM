package com.shekh.bddm.data

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** Item 150: Android calls for the default-browser setting. The decisions live in [DefaultBrowserPolicy]. */
object DefaultBrowser {
    private fun roleManager(ctx: Context): RoleManager? =
        if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(RoleManager::class.java) else null

    fun isDefault(ctx: Context): Boolean {
        val rm = roleManager(ctx)
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) return rm.isRoleHeld(RoleManager.ROLE_BROWSER)
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")).addCategory(Intent.CATEGORY_BROWSABLE)
        val found = ctx.packageManager.resolveActivity(probe, 0)?.activityInfo?.packageName
        return found == ctx.packageName
    }

    fun step(ctx: Context): DefaultBrowserPolicy.Step {
        val rm = roleManager(ctx)
        val available = rm?.isRoleAvailable(RoleManager.ROLE_BROWSER) == true
        return DefaultBrowserPolicy.plan(Build.VERSION.SDK_INT, available, isDefault(ctx))
    }

    /** The intent to launch for [step], or null when a role dialog is not needed. */
    fun roleRequestIntent(ctx: Context): Intent? =
        roleManager(ctx)?.createRequestRoleIntent(RoleManager.ROLE_BROWSER)

    /** Default apps settings, then the general settings screen if this phone has no such page. */
    fun openDefaultAppsSettings(ctx: Context) {
        val tries = listOf(
            Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in tries) {
            try {
                ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (_: ActivityNotFoundException) { }
        }
    }
}
