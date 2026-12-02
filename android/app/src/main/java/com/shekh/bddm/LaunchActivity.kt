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
 * already running. A plain tap opens the browser on a new tab with the address bar focused.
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
            LaunchPolicy.LauncherRoute.NewTab -> startActivity(
                Intent(this, BrowserActivity::class.java)
                    .putExtra(LaunchPolicy.EXTRA_NEW_TAB, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            LaunchPolicy.LauncherRoute.Popup -> forward(ShareActivity::class.java, src, internal = false)
            LaunchPolicy.LauncherRoute.Browser -> forward(BrowserActivity::class.java, src, internal = true)
        }
        finish()
        overridePendingTransition(0, 0)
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
