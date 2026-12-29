package com.shekh.bddm.data

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class Prefs(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("bddm", Context.MODE_PRIVATE)

    private val _themeFlow = MutableStateFlow(sp.getString("theme", "dark") ?: "dark")
    val themeFlow: StateFlow<String> = _themeFlow.asStateFlow()

    var theme: String
        get() = sp.getString("theme", "dark") ?: "dark"
        set(v) {
            sp.edit().putString("theme", v).apply()
            _themeFlow.value = v
        }

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifiOnly", false)
        set(v) { sp.edit().putBoolean("wifiOnly", v).apply() }

    /** Item 218: automatically retry failed browser pages on the other network (Wi-Fi <-> mobile data). */
    var networkFallback: Boolean
        get() = sp.getBoolean("networkFallback", true)
        set(v) { sp.edit().putBoolean("networkFallback", v).apply() }

    var adBlocker: Boolean
        get() = sp.getBoolean("adBlocker", true)
        set(v) { sp.edit().putBoolean("adBlocker", v).apply() }

    var blockPopups: Boolean
        get() = sp.getBoolean("blockPopups", true)
        set(v) { sp.edit().putBoolean("blockPopups", v).apply() }

    var blockTrackers: Boolean
        get() = sp.getBoolean("blockTrackers", true)
        set(v) { sp.edit().putBoolean("blockTrackers", v).apply() }

    var filterListAutoUpdate: Boolean
        get() = sp.getBoolean("filterListAutoUpdate", true)
        set(v) { sp.edit().putBoolean("filterListAutoUpdate", v).apply() }

    fun filterListOn(id: String): Boolean = sp.getBoolean("filterList_$id", true)
    fun setFilterListOn(id: String, v: Boolean) { sp.edit().putBoolean("filterList_$id", v).apply() }

    var searchSuggestions: Boolean
        get() = sp.getBoolean("searchSuggestions", true)
        set(v) { sp.edit().putBoolean("searchSuggestions", v).apply() }

    /** Item 147: close tabs not used for this long (never the active tab). */
    var tabAutoClose: AutoCleanAfter
        get() = AutoCleanAfter.fromId(sp.getString("tabAutoClose", null))
        set(v) { sp.edit().putString("tabAutoClose", v.id).apply() }

    /** Item 148: browser history older than this is cleared automatically. */
    var historyAutoClear: AutoCleanAfter
        get() = AutoCleanAfter.fromId(sp.getString("historyAutoClear", null))
        set(v) { sp.edit().putString("historyAutoClear", v.id).apply() }

    var searchEngine: String
        get() = sp.getString("searchEngine", "https://www.google.com/search?q=") ?: "https://www.google.com/search?q="
        set(v) { sp.edit().putString("searchEngine", v).apply() }

    var notifications: Boolean
        get() = sp.getBoolean("notifications", true)
        set(v) { sp.edit().putBoolean("notifications", v).apply() }

    var checkUpdates: Boolean
        get() = sp.getBoolean("checkUpdates", true)
        set(v) { sp.edit().putBoolean("checkUpdates", v).apply() }

    // Item 194: automatic update check memory.
    var updateLastCheckMs: Long
        get() = sp.getLong("updateLastCheckMs", 0L)
        set(v) { sp.edit().putLong("updateLastCheckMs", v).apply() }

    var updateNotifiedVersion: String
        get() = sp.getString("updateNotifiedVersion", "") ?: ""
        set(v) { sp.edit().putString("updateNotifiedVersion", v).apply() }

    var updateDismissedVersion: String
        get() = sp.getString("updateDismissedVersion", "") ?: ""
        set(v) { sp.edit().putString("updateDismissedVersion", v).apply() }

    var updateAvailableVersion: String
        get() = sp.getString("updateAvailableVersion", "") ?: ""
        set(v) { sp.edit().putString("updateAvailableVersion", v).apply() }

    var updateAvailableUrl: String
        get() = sp.getString("updateAvailableUrl", "") ?: ""
        set(v) { sp.edit().putString("updateAvailableUrl", v).apply() }

    var siteAdblockOverrides: String
        get() = sp.getString("siteAdblock", "{}") ?: "{}"
        set(v) { sp.edit().putString("siteAdblock", v).apply() }

    var openPolicyJson: String
        get() = sp.getString("openPolicy", "{}") ?: "{}"
        set(v) { sp.edit().putString("openPolicy", v).apply() }

    fun openPolicy(host: String): String = OpenPolicy.get(openPolicyJson, host)

    fun adblockOnFor(host: String): Boolean {
        if (!adBlocker) return false
        return try {
            val o = JSONObject(siteAdblockOverrides)
            if (o.has(host)) o.optBoolean(host, true) else true
        } catch (_: Exception) { true }
    }

    fun setAdblockFor(host: String, on: Boolean) {
        val o = try { JSONObject(siteAdblockOverrides) } catch (_: Exception) { JSONObject() }
        o.put(host, on)
        siteAdblockOverrides = o.toString()
    }

    fun downloadDirFile(): File {
        val custom = sp.getString("downloadDir", "") ?: ""
        if (custom.isNotBlank()) return File(custom)
        val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(pub, "BDDM")
    }

    fun setDownloadDir(path: String) {
        sp.edit().putString("downloadDir", path).apply()
    }

    fun syncFromEngine(json: String) {
        try {
            val o = JSONObject(json)
            theme = o.optString("theme", theme)
            wifiOnly = o.optBoolean("wifiOnly", wifiOnly)
            adBlocker = o.optBoolean("adBlocker", adBlocker)
            blockPopups = o.optBoolean("blockPopups", blockPopups)
            blockTrackers = o.optBoolean("blockTrackers", blockTrackers)
            filterListAutoUpdate = o.optBoolean("filterListAutoUpdate", filterListAutoUpdate)
            notifications = o.optBoolean("notifications", notifications)
            checkUpdates = o.optBoolean("checkUpdates", checkUpdates)
            val dir = o.optString("downloadDir", "")
            if (dir.isNotBlank()) setDownloadDir(dir)
        } catch (_: Exception) {}
    }
}
