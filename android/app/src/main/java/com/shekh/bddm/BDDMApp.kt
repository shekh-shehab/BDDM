package com.shekh.bddm

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.shekh.bddm.data.AdBlocker
import com.shekh.bddm.data.EngineHolder
import com.shekh.bddm.data.Prefs
import com.shekh.bddm.data.LaterStore
import com.shekh.bddm.data.VideoJobs
import com.shekh.bddm.data.YtDlp
import java.io.File

class BDDMApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var adBlocker: AdBlocker
        private set

    /** Item 62: the pairing with the PC (secret kept encrypted with an Android Keystore key). */
    val phonePairing: com.shekh.bddm.data.PhonePairing by lazy {
        com.shekh.bddm.data.PhonePairing(
            com.shekh.bddm.data.PrefsPairingKv(this),
            com.shekh.bddm.data.KeystoreSecretCipher(),
        )
    }

    /** Item 64: sends links to the paired PC (outbox + relay). */
    val phoneSender: com.shekh.bddm.data.PhoneSender by lazy {
        com.shekh.bddm.data.PhoneSender(
            phonePairing,
            com.shekh.bddm.data.PhoneOutbox(com.shekh.bddm.data.PrefsOutboxStore(this)),
            com.shekh.bddm.data.PhoneName.of(Build.MANUFACTURER, Build.MODEL),
        )
    }

    /** The installed app's real version (the Go engine's built-in constant is not rebuilt for every release). */
    val versionName: String by lazy {
        try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }

    /**
     * Item 187: how many browser / downloads screens this process has created. It lives in memory
     * only, so it is 0 exactly when the app was fully closed (new process) and above 0 while the
     * app is still running in the background.
     */
    val screensCreatedInProcess = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        com.shekh.bddm.data.Referers.attach(getSharedPreferences("bddm_referers", MODE_PRIVATE))
        createNotificationChannel()
        val cfg = File(filesDir, "engine").apply { mkdirs() }
        val dl = prefs.downloadDirFile().apply { mkdirs() }
        EngineHolder.init(cfg.absolutePath, dl.absolutePath)
        LaterStore.init(this)
        com.shekh.bddm.data.NetworkWatcher.init(this, prefs)
        com.shekh.bddm.data.NetworkWatcher.apply()
        com.shekh.bddm.browser.BrowserNetworkFallback.init(this, prefs)
        val s = EngineHolder.snap.value
        if (s.contains("\"status\":\"Downloading\"") || s.contains("\"status\":\"Queued\"")) {
            com.shekh.bddm.data.Downloads.kick(this)
        }
        // Item 194: look for a new Android release in the background (throttled, setting respected).
        com.shekh.bddm.data.UpdateChecker.onAppVisible()
        adBlocker = AdBlocker(this, prefs)
        adBlocker.loadAsync()
        VideoJobs.init(this)
        YtDlp.initAsync(this)
        com.shekh.bddm.data.SendToPc.syncShareTarget(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(
                CHANNEL,
                getString(R.string.download_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            ch.description = getString(R.string.download_channel_desc)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    companion object {
        const val CHANNEL = "bddm_downloads"
        lateinit var instance: BDDMApp
            private set
    }
}
