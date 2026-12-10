package com.shekh.bddm

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.shekh.bddm.browser.BrowserActivity
import com.shekh.bddm.data.HandoffPolicy
import com.shekh.bddm.data.LaunchPolicy

/**
 * Item 149: the home-screen icon entry. It has no screen. Every tap starts a fresh instance
 * (own task, never in Recents), so BDDM always hears about the tap, even when the browser is
 * already running.
 * Item 187: a plain tap while BDDM is still running in the background goes back to the screen
 * that was showing. A plain tap after BDDM was fully closed opens the browser on a blank start
 * page; the saved tabs stay open in the tab switcher.
 * A link or file handed over through this entry still goes to the confirm popup (item 138).
 */
class LaunchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val src = intent
        val extras = stringExtras(src)
        val route = LaunchPolicy.launcherRoute(
            action = src.action,
            categories = src.categories ?: emptySet(),
            url = src.dataString ?: src.getStringExtra(Intent.EXTRA_TEXT),
            mime = src.type,
            extraText = src.getStringExtra(Intent.EXTRA_TEXT),
            extras = extras,
            scheme = src.data?.scheme,
            isInternalLaunch = src.getBooleanExtra("com.shekh.bddm.INTERNAL", false),
        )
        when (route) {
            LaunchPolicy.LauncherRoute.NewTab -> onPlainIconTap()
            LaunchPolicy.LauncherRoute.Popup -> forward(ShareActivity::class.java, src, internal = false)
            LaunchPolicy.LauncherRoute.Browser -> forward(BrowserActivity::class.java, src, internal = true)
        }
        finish()
        overridePendingTransition(0, 0)
    }

    /** Item 187: resume the running app, or open the start page after a full close. */
    private fun onPlainIconTap() {
        val screens = BDDMApp.instance.screensCreatedInProcess.get()
        when (LaunchPolicy.iconTap(screens)) {
            LaunchPolicy.IconTap.Resume -> {
                // Bring BDDM's own task forward as it is, so Downloads on top of the browser stays on top.
                if (!bringAppTaskToFront()) {
                    startActivity(Intent(this, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            LaunchPolicy.IconTap.StartPage -> startActivity(
                Intent(this, BrowserActivity::class.java)
                    .putExtra(LaunchPolicy.EXTRA_START_PAGE, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun bringAppTaskToFront(): Boolean {
        return try {
            val am = getSystemService(android.app.ActivityManager::class.java) ?: return false
            val main = packageName
            val task = am.appTasks.firstOrNull { t ->
                val info = t.taskInfo
                listOfNotNull(info.baseActivity, info.topActivity, info.baseIntent?.component).any {
                    it.packageName == main &&
                        (it.className == BrowserActivity::class.java.name || it.className == MainActivity::class.java.name)
                }
            } ?: return false
            task.moveToFront()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun forward(cls: Class<*>, src: Intent, internal: Boolean) {
        val next = Intent(this, cls).apply {
            action = src.action
            val d = src.data
            val typ = src.type
            when {
                d != null && !typ.isNullOrBlank() -> setDataAndType(d, typ)
                d != null -> data = d
                !typ.isNullOrBlank() -> type = typ
            }
            src.extras?.let { putExtras(it) }
            if (internal) putExtra("com.shekh.bddm.INTERNAL", true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        startActivity(next)
    }

    private fun stringExtras(intent: Intent): Map<String, String> {
        val bundle = intent.extras ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (key in bundle.keySet()) {
            when (val v = bundle.get(key) ?: continue) {
                is String -> if (v.isNotBlank()) out[key] = v
                is Number -> out[key] = v.toString()
                is Boolean -> out[key] = v.toString()
            }
        }
        return out
    }
}
