package com.shekh.bddm.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.shekh.bddm.BDDMApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Item 64: the outbox list in its own prefs file. */
class PrefsOutboxStore(ctx: Context) : OutboxStore {
    private val sp = ctx.getSharedPreferences("bddm_outbox", Context.MODE_PRIVATE)
    override fun load(): String? = sp.getString("links", null)
    override fun save(json: String) { sp.edit().putString("links", json).apply() }
}

/** Item 64: "Send to PC" from anywhere in the app, with the user-facing messages. */
object SendToPc {
    private const val SEND_WORK = "bddm-send-to-pc"
    private const val RECEIPT_WORK = "bddm-pc-receipts"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isPaired(): Boolean = BDDMApp.instance.phonePairing.isPaired()

    /** Sends in the background and shows a short message. Safe to call from an activity that finishes at once. */
    fun send(ctx: Context, url: String, title: String = "", referer: String = "", filename: String = "") {
        val app = ctx.applicationContext
        scope.launch {
            val (outcome, _) = BDDMApp.instance.phoneSender.send(url, title, referer, filename)
            val pc = BDDMApp.instance.phonePairing.state()?.pcName ?: "your PC"
            val msg = message(outcome, pc)
            withContext(Dispatchers.Main) { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
            when (outcome) {
                SendOutcome.QUEUED_OFFLINE -> kick(app)
                SendOutcome.SENT -> scheduleReceiptCheck(app, delayMinutes = 1)
                else -> {}
            }
        }
    }

    fun message(outcome: SendOutcome, pc: String): String = when (outcome) {
        SendOutcome.SENT -> "Sent to $pc. It downloads there when BDDM is open on the PC."
        SendOutcome.QUEUED_OFFLINE -> "No connection right now. BDDM will send it to $pc when you are back online."
        SendOutcome.NOT_PAIRED -> "Pair BDDM with your PC first: Settings, then Phone link."
        SendOutcome.BAD_LINK -> "Only web links and magnet links can be sent to the PC."
        SendOutcome.REFUSED -> "The link could not be sent. See Settings, then Phone link."
    }

    /** Sends WAITING links as soon as there is a network (retries with backoff). */
    fun kick(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<SendToPcWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(SEND_WORK, ExistingWorkPolicy.REPLACE, req)
    }

    /** Looks for "delivered" receipts later, while sent links wait for the PC. */
    fun scheduleReceiptCheck(ctx: Context, delayMinutes: Long = 15) {
        val req = OneTimeWorkRequestBuilder<SendToPcWorker>()
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(RECEIPT_WORK, ExistingWorkPolicy.REPLACE, req)
    }

    /** The "Send to PC" share target is shown only while this phone is paired. */
    fun syncShareTarget(ctx: Context) {
        val on = isPaired()
        val cn = ComponentName(ctx, "com.shekh.bddm.SendToPcActivity")
        val want = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        try {
            if (ctx.packageManager.getComponentEnabledSetting(cn) != want) {
                ctx.packageManager.setComponentEnabledSetting(cn, want, PackageManager.DONT_KILL_APP)
            }
        } catch (_: Exception) {
        }
    }
}

/** Item 64: sends waiting links and reads the PC's receipts. */
class SendToPcWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val sender = BDDMApp.instance.phoneSender
        if (!BDDMApp.instance.phonePairing.isPaired()) return@withContext Result.success()
        val allSent = sender.flush()
        sender.checkReceipts()
        if (!allSent) return@withContext Result.retry()
        if (sender.outbox.awaitingDelivery().isNotEmpty()) SendToPc.scheduleReceiptCheck(applicationContext)
        Result.success()
    }
}
