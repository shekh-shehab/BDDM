package com.shekh.bddm.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Item 194: automatic update check with a system notification and an in-app banner.
 *
 * The check itself is the Go bridge's CheckUpdate (GitHub releases list, android-v* tags only,
 * drafts skipped, numeric dotted version compare). [UpdatePolicy] holds the decisions so they
 * can be unit tested without Android.
 */
object UpdatePolicy {
    const val CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    /** A newer release that can be offered. */
    data class Available(val version: String, val url: String)

    /** Automatic checks: only when the setting is on, and at most once every 6 hours. */
    fun shouldAutoCheck(enabled: Boolean, lastCheckMs: Long, nowMs: Long): Boolean {
        if (!enabled) return false
        if (lastCheckMs <= 0L) return true
        // A clock moved backwards should not block checks forever.
        if (nowMs < lastCheckMs) return true
        return nowMs - lastCheckMs >= CHECK_INTERVAL_MS
    }

    /** Numeric dotted compare: 1 if a > b, -1 if a < b, 0 if equal ("v" prefix allowed). */
    fun compareVersions(a: String, b: String): Int {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return if (p > q) 1 else -1
        }
        return 0
    }

    private fun parts(s: String): List<Int> =
        s.trim().removePrefix("v").removePrefix("V").split('.').map { p ->
            p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }

    /** A plain release version such as "1.9.4"; test / diagnostic tags ("1.9.1-diag177") are not. */
    fun isReleaseVersion(v: String): Boolean =
        Regex("""^v?\d+(\.\d+)*$""").matches(v.trim())

    /**
     * Reads the JSON from CheckUpdate. Returns the newer release, or null when up to date,
     * on error, or when there is no link to open. [pickApk] chooses the ABI-matched APK.
     */
    fun parse(raw: String?, current: String, abis: List<String>, pickApk: (JSONObject, List<String>) -> String?): Available? {
        val o = try { JSONObject(raw ?: "{}") } catch (_: Exception) { return null }
        if (o.optString("error").isNotBlank()) return null
        if (!o.optBoolean("ok", true)) return null
        val ver = o.optString("version").trim().removePrefix("v")
        if (ver.isBlank() || !isReleaseVersion(ver)) return null
        if (!o.optBoolean("newer")) return null
        if (current.isNotBlank() && compareVersions(ver, current) <= 0) return null
        val apk = try { pickApk(o, abis) } catch (_: Exception) { null }
        val url = apk?.takeIf { it.isNotBlank() } ?: o.optString("url").takeIf { it.isNotBlank() } ?: return null
        if (!url.startsWith("https://")) return null
        return Available(ver, url)
    }

    /** Notify once per new version: again only when a newer version than the last notified one arrives. */
    fun shouldNotify(version: String, lastNotified: String): Boolean =
        lastNotified.isBlank() || compareVersions(version, lastNotified) > 0

    /** The banner shows unless this version (or a newer one) was dismissed. */
    fun bannerVisible(version: String, dismissed: String): Boolean =
        dismissed.isBlank() || compareVersions(version, dismissed) > 0
}

/** Where the update check remembers its times and versions (Prefs in the app, a map in tests). */
interface UpdateStore {
    var lastCheckMs: Long
    var notifiedVersion: String
    var dismissedVersion: String
    var availableVersion: String
    var availableUrl: String
}

class PrefsUpdateStore(private val p: Prefs) : UpdateStore {
    override var lastCheckMs: Long
        get() = p.updateLastCheckMs
        set(v) { p.updateLastCheckMs = v }
    override var notifiedVersion: String
        get() = p.updateNotifiedVersion
        set(v) { p.updateNotifiedVersion = v }
    override var dismissedVersion: String
        get() = p.updateDismissedVersion
        set(v) { p.updateDismissedVersion = v }
    override var availableVersion: String
        get() = p.updateAvailableVersion
        set(v) { p.updateAvailableVersion = v }
    override var availableUrl: String
        get() = p.updateAvailableUrl
        set(v) { p.updateAvailableUrl = v }
}

/**
 * Item 194 logic shared by the automatic check and Settings "Check now".
 * [notify] posts the system notification and returns true when it was posted.
 */
class UpdateFlow(
    private val store: UpdateStore,
    private val currentVersion: () -> String,
    private val autoEnabled: () -> Boolean,
    private val fetch: () -> String?,
    private val pickApk: (JSONObject, List<String>) -> String?,
    private val abis: () -> List<String>,
    private val notify: (UpdatePolicy.Available) -> Boolean,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _banner = MutableStateFlow<UpdatePolicy.Available?>(null)
    /** The update to show on the Downloads screen, or null when there is none (or it was dismissed). */
    val banner: StateFlow<UpdatePolicy.Available?> = _banner
    private val running = AtomicBoolean(false)

    /** Shows a remembered update (from an earlier check) after the app restarts, without a network call. */
    fun restore() {
        val v = store.availableVersion
        val u = store.availableUrl
        val cur = currentVersion()
        if (v.isBlank() || u.isBlank() || !UpdatePolicy.isReleaseVersion(v)) return
        if (cur.isNotBlank() && UpdatePolicy.compareVersions(v, cur) <= 0) {
            store.availableVersion = ""; store.availableUrl = ""
            return
        }
        _banner.value = if (UpdatePolicy.bannerVisible(v, store.dismissedVersion)) UpdatePolicy.Available(v, u) else null
    }

    /** Automatic check on launch / resume. Returns true when a check actually ran. */
    fun autoCheck(): Boolean {
        if (!UpdatePolicy.shouldAutoCheck(autoEnabled(), store.lastCheckMs, clock())) return false
        if (!running.compareAndSet(false, true)) return false
        try {
            store.lastCheckMs = clock()
            val raw = try { fetch() } catch (_: Exception) { null }
            apply(raw, allowNotify = true)
            return true
        } finally {
            running.set(false)
        }
    }

    /** Settings "Check now": the raw JSON the screen already fetched. Updates the banner, no notification. */
    fun onManualResult(raw: String?) {
        store.lastCheckMs = clock()
        apply(raw, allowNotify = false)
    }

    fun dismiss(version: String) {
        store.dismissedVersion = version
        if (_banner.value?.version == version) _banner.value = null
    }

    private fun apply(raw: String?, allowNotify: Boolean) {
        val found = UpdatePolicy.parse(raw, currentVersion(), abis(), pickApk)
        if (found == null) {
            // Only clear a remembered update when the answer is a real "up to date", not an error.
            if (isUpToDate(raw)) {
                store.availableVersion = ""; store.availableUrl = ""
                _banner.value = null
            }
            return
        }
        store.availableVersion = found.version
        store.availableUrl = found.url
        _banner.value = if (UpdatePolicy.bannerVisible(found.version, store.dismissedVersion)) found else null
        if (allowNotify && UpdatePolicy.shouldNotify(found.version, store.notifiedVersion)) {
            val posted = try { notify(found) } catch (_: Exception) { false }
            if (posted) store.notifiedVersion = found.version
        }
    }

    private fun isUpToDate(raw: String?): Boolean {
        val o = try { JSONObject(raw ?: return false) } catch (_: Exception) { return false }
        if (o.optString("error").isNotBlank() || !o.optBoolean("ok", false)) return false
        val ver = o.optString("version").trim()
        if (!o.optBoolean("newer")) return true
        val cur = currentVersion()
        return ver.isNotBlank() && cur.isNotBlank() && UpdatePolicy.compareVersions(ver, cur) <= 0
    }
}

/** Item 194: the app-wide instance. */
object UpdateChecker {
    const val CHANNEL = "updates"
    private const val NOTIF_ID = 1940

    @Volatile private var flow: UpdateFlow? = null

    private val bannerState = MutableStateFlow<UpdatePolicy.Available?>(null)
    val banner: StateFlow<UpdatePolicy.Available?> get() = bannerState

    @Synchronized
    private fun flow(): UpdateFlow? {
        flow?.let { return it }
        val app = try { BDDMApp.instance } catch (_: Exception) { return null }
        val f = UpdateFlow(
            store = PrefsUpdateStore(app.prefs),
            currentVersion = { app.versionName },
            autoEnabled = { app.prefs.checkUpdates },
            fetch = { EngineHolder.engine?.checkUpdate(app.versionName) },
            pickApk = { o, abis -> OpenPolicy.pickApkUrl(o, abis) },
            abis = { Build.SUPPORTED_ABIS?.toList() ?: listOf("arm64-v8a") },
            notify = { postNotification(app, it) },
        )
        f.restore()
        bannerState.value = f.banner.value
        flow = f
        return f
    }

    /** Call when the app starts or comes back to the foreground. Runs off the main thread. */
    fun onAppVisible() {
        Thread {
            try {
                val f = flow() ?: return@Thread
                f.autoCheck()
                bannerState.value = f.banner.value
            } catch (_: Throwable) {}
        }.apply { isDaemon = true; name = "bddm-update-check" }.start()
    }

    /** Settings "Check now" passes the JSON it got from CheckUpdate. */
    fun onManualResult(raw: String?) {
        try {
            val f = flow() ?: return
            f.onManualResult(raw)
            bannerState.value = f.banner.value
        } catch (_: Throwable) {}
    }

    fun dismiss(version: String) {
        try {
            val f = flow() ?: return
            f.dismiss(version)
            bannerState.value = f.banner.value
        } catch (_: Throwable) {}
    }

    private fun postNotification(ctx: Context, u: UpdatePolicy.Available): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return false
            val nm = NotificationManagerCompat.from(ctx)
            if (!nm.areNotificationsEnabled()) return false
            if (Build.VERSION.SDK_INT >= 26) {
                val ch = NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT)
                ch.description = "Tells you when a new BDDM version is available"
                ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(u.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(
                ctx, NOTIF_ID, view,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle("BDDM ${u.version} is available")
                .setContentText("Tap to download and install the update.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            nm.notify(NOTIF_ID, n)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
    }
}
