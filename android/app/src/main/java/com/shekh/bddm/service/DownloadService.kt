package com.shekh.bddm.service

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.MainActivity
import com.shekh.bddm.R
import com.shekh.bddm.browser.StreamCatcher
import com.shekh.bddm.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File

/**
 * Shows one live notification for engine (multi-part) downloads and yt-dlp video downloads,
 * and stops itself as soon as nothing is running (bug 113).
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: kotlinx.coroutines.Job? = null
    private val videoSlots = Semaphore(2)
    private val runningIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var pendingVideos = 0
    @Volatile private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
    }

    @Volatile private var lastStatus: Status? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must call startForeground quickly after startForegroundService.
        // Item 123: a tapped download shows "Starting download…" with its name right away.
        val starting = intent?.getStringExtra(EXTRA_NAME)
        showStatus(StartStatus.forKick(starting, lastStatus))
        if (loopJob?.isActive != true) loopJob = scope.launch { loop() }
        when (intent?.action) {
            ACTION_VIDEO -> {
                val url = intent.getStringExtra(EXTRA_URL)
                if (url != null && VideoJobs.jobs.value.none { it.url == url && it.active }) {
                    val format = intent.getStringExtra(EXTRA_FORMAT) ?: "best"
                    val dir = intent.getStringExtra(EXTRA_DIR) ?: BDDMApp.instance.prefs.downloadDirFile().absolutePath
                    val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { url }
                    val referer = intent.getStringExtra(EXTRA_REFERER).orEmpty()
                    val jobId = "v" + System.nanoTime().toString(36)
                    VideoJobs.add(VideoJob(id = jobId, url = url, title = title, referer = referer, format = format, dir = dir))
                }
            }
            ACTION_CANCEL -> {
                val id = intent.getStringExtra(EXTRA_JOB_ID)
                if (id != null && VideoJobs.get(id)?.format == com.shekh.bddm.data.TelegramStream.FORMAT) {
                    com.shekh.bddm.browser.TelegramDownloads.cancel(id)
                } else if (id != null) {
                    VideoJobs.update(id, persistNow = true) { if (it.active) it.copy(status = "Cancelled", message = "Cancelled", speed = 0.0) else it }
                    YtDlp.cancel(id)
                }
            }
        }
        return START_NOT_STICKY
    }

    data class Status(val title: String, val text: String, val percent: Int, val active: Int, val queued: Int)

    private fun showStatus(s: Status) {
        lastStatus = s
        val open = openDownloadsPending(0)
        val b = NotificationCompat.Builder(this, BDDMApp.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(s.title)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            // Item 123: Android 12+ may hold a foreground-service notification back for up
            // to 10 s unless the app asks for it to be shown at once.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (s.text.isNotBlank()) b.setContentText(s.text)
        if (s.active > 0 || s.queued > 0) {
            if (s.percent in 0..100) b.setProgress(100, s.percent, false) else b.setProgress(0, 0, true)
        }
        val n = b.build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
            inForeground = true
        } catch (_: Exception) { }
    }

    private suspend fun loop() {
        var idleTicks = 0
        while (currentCoroutineContext().isActive) {
            EngineHolder.refresh()
            NetworkWatcher.retryFailed()
            pumpVideos()
            val snap = parseSnap(EngineHolder.snap.value)
            notifyFinished(snap)
            val videos = VideoJobs.jobs.value.filter { it.active }
            val goActive = snap.jobs.filter { it.status == "Downloading" }
            val goQueued = snap.jobs.count { it.status == "Queued" }
            val busy = goActive.isNotEmpty() || goQueued > 0 || videos.isNotEmpty() || pendingVideos > 0
            if (!busy) {
                idleTicks++
                if (idleTicks >= 3) {
                    stopSelfNow()
                    return
                }
            } else {
                idleTicks = 0
                showStatus(summarize(goActive, goQueued, videos))
            }
            delay(1000)
        }
    }

    /** Pure aggregation: one line for everything that is running. */
    private fun summarize(go: List<com.shekh.bddm.data.Job>, goQueued: Int, videos: List<VideoJob>): Status {
        val items = go.map { NotifySummary.Item(it.name, it.done, it.size, it.speed) } +
            videos.map { NotifySummary.Item(it.title, it.doneBytes, it.total, it.speed, it.percent, it.message, it.totalEstimated, it.part, it.parts, it.mergePercent) }
        val r = NotifySummary.build(items, goQueued, NetworkWatcher.waitingReason())
        return Status(r.title, r.text, r.percent, items.size, goQueued)
    }

    /**
     * Item 180: every half second, reads ffmpeg's progress file for this job and, once a
     * merge/remux step has started and its length is known, puts the percentage on the card
     * and the notification. The first merge line from yt-dlp also switches the card to
     * "Merging to MP4…" straight away (the progress callback is throttled to 400 ms).
     */
    private fun startMergePoller(jobId: String, merge: MergeProgressTracker): java.util.concurrent.ScheduledFuture<*> {
        return mergePollers.scheduleWithFixedDelay({
            try {
                if (!merge.isMerging()) return@scheduleWithFixedDelay
                val pct = merge.percent()
                VideoJobs.update(jobId) {
                    if (it.status == "Cancelled" || !it.active) it
                    else it.copy(
                        message = if (MergeStatus.isMerging(it.message)) it.message else MergeStatus.MERGING,
                        mergePercent = if (pct >= 0f) maxOf(pct, it.mergePercent) else it.mergePercent,
                        speed = 0.0, eta = 0,
                    )
                }
            } catch (_: Throwable) { }
        }, 500, 500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun stopMergePoller(f: java.util.concurrent.ScheduledFuture<*>) {
        f.cancel(false)
    }

    private fun stopSelfNow() {
        try { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        inForeground = false
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // App swiped away: if nothing runs, take the notification down right away.
        val snap = parseSnap(EngineHolder.snap.value)
        val busy = snap.jobs.any { it.status == "Downloading" || it.status == "Queued" } ||
            VideoJobs.jobs.value.any { it.active } || pendingVideos > 0
        if (!busy) stopSelfNow()
        super.onTaskRemoved(rootIntent)
    }

    private val notified = HashSet<String>()
    private var primed = false
    private fun notifyFinished(s: Snap) {
        if (!primed) {
            // Do not re-announce downloads that finished before this service started.
            s.jobs.filter { it.status == "Done" || it.status == "Error" }.forEach { notified.add(it.status + it.id) }
            primed = true
            return
        }
        for (j in s.jobs) {
            if (j.status == "Done" && notified.add("Done" + j.id)) {
                scanFile(File(j.dir, j.name).absolutePath)
                if (BDDMApp.instance.prefs.notifications) notify(j.id.hashCode(), j.name, "Download finished")
            }
            if (j.status == "Error" && notified.add("Error" + j.id)) {
                if (!RetryPolicy.isNetworkError(j.error) && BDDMApp.instance.prefs.notifications) {
                    notify(j.id.hashCode(), j.name.ifBlank { "Download" }, j.error.ifBlank { "Download failed" })
                }
            }
            if (j.status != "Error") notified.remove("Error" + j.id)
        }
    }

    /** Item 37: make finished files show up in Gallery / Files right away. */
    private fun scanFile(path: String) {
        try { MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null, null) } catch (_: Exception) {}
    }

    private fun notify(id: Int, title: String, text: String) {
        val open = openDownloadsPending(1)
        val n = NotificationCompat.Builder(this, BDDMApp.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentTitle(title.ifBlank { "BDDM" })
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(this).notify(id, n) } catch (_: SecurityException) {}
    }


    /** Notification taps open the downloads list; the browser is underneath so Back returns to it (item 119). */
    private fun openDownloadsPending(requestCode: Int): PendingIntent {
        val downloads = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return TaskStackBuilder.create(this)
            .addNextIntentWithParentStack(downloads)
            .getPendingIntent(requestCode, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)!!
    }

    /** Start any queued video jobs that are not already running. */
    private fun pumpVideos() {
        for (job in VideoJobs.jobs.value) {
            if (job.status != "Queued") continue
            // Item 208: Telegram Web downloads are read by the Telegram Web tab, not yt-dlp.
            if (job.format == com.shekh.bddm.data.TelegramStream.FORMAT) {
                com.shekh.bddm.browser.TelegramDownloads.resume(this, job.id)
                continue
            }
            if (!runningIds.add(job.id)) continue
            pendingVideos++
            val j = job
            scope.launch {
                try {
                    val ua = j.userAgent.ifBlank { BrowserAuth.browserUserAgent() }
                    val cookie = j.cookie.ifBlank { BrowserAuth.cookieHeader(j.url, j.referer) }
                    val dir = File(j.dir.ifBlank { BDDMApp.instance.prefs.downloadDirFile().absolutePath })
                    videoSlots.withPermit { runVideo(j.id, j.url, j.format, dir, j.referer, cookie, ua, j.title, j.outputName) }
                } finally {
                    runningIds.remove(j.id)
                    pendingVideos--
                }
            }
        }
    }

    private suspend fun runVideo(jobId: String, url: String, format: String, dir: File, referer: String, cookie: String, ua: String, title: String, outputName: String = "") {
        if (VideoJobs.get(jobId)?.status == "Cancelled") return
        val maxAttempts = 3
        var attempt = 1
        var allRefused = false  // bug 153: every Referer we know was refused with 401/403
        while (true) {
            // Item 45: honour Wi-Fi only / offline.
            while (!NetworkWatcher.allowed()) {
                if (VideoJobs.get(jobId)?.status == "Cancelled") return
                VideoJobs.update(jobId) { it.copy(status = "Queued", message = NetworkWatcher.waitingReason(), speed = 0.0) }
                delay(2000)
            }
            VideoJobs.update(jobId) {
                it.copy(status = "Downloading", attempt = attempt,
                    message = if (YtDlp.updating) "Updating the video engine…" else if (attempt > 1) "Retrying ($attempt/$maxAttempts)…" else "Starting…")
            }
            var lastUi = 0L
            // Item 180: follows ffmpeg's merge progress for this job (video only, not MP3).
            val isAudio = format.startsWith("audio:") || format == "bestaudio"
            val mergeFile = YtDlp.mergeProgressFile(jobId).also { it.delete() }
            val merge = MergeProgressTracker(mergeFile, YtDlp::ffmpegInfo)
            val mergePoller = if (isAudio) null else startMergePoller(jobId, merge)
            try {
                var useUrl = url
                var useCookie = cookie
                if (!YtDlp.looksLikeMedia(useUrl) && !YtDlp.isSitePage(useUrl)) {
                    VideoJobs.update(jobId) { it.copy(message = "Looking for the video on this page…") }
                    val caught = try { StreamCatcher.capture(useUrl, referer, ua) } catch (_: Throwable) { null }
                    if (!caught.isNullOrBlank()) {
                        useUrl = caught
                        useCookie = BrowserAuth.cookieHeader(useUrl, referer)
                    }
                }
                // Bug 153: the video server may want the player site as Referer, not the page. Current one first;
                // only a 401/403 moves on to the player's site, the player's address, the tab's page.
                var useReferer = referer
                if (YtDlp.looksLikeMedia(useUrl) && !YtDlp.isSitePage(useUrl)) {
                    val frame = Referers.frameFor(useUrl)
                    val tab = Referers.pageFor(useUrl).ifBlank { referer }
                    if (Referers.candidates(referer, frame, tab).size > 1) {
                        VideoJobs.update(jobId) { it.copy(message = "Checking the video link…") }
                        when (val r = Referers.resolveLive(useUrl, referer, frame, tab)) {
                            is Referers.Result.Chosen -> {
                                useReferer = r.referer
                                useCookie = BrowserAuth.cookieHeader(useUrl, useReferer)
                                VideoJobs.update(jobId) { it.copy(referer = r.referer) }
                                allRefused = false
                            }
                            is Referers.Result.AllRefused -> allRefused = true
                            is Referers.Result.Keep -> allRefused = false
                        }
                    }
                }
                val limit = try { JSONObject(EngineHolder.settings.value).optLong("httpDownloadLimit", 0) } catch (_: Exception) { 0L }
                val sizes = SizeStabilizer()
                fun progress(pct: Float, eta: Long, line: String) {
                    if (!isAudio) merge.onYtLine(line)
                    val p = YtProgressParser.parse(line)
                    val shownTotal = if (p != null) sizes.update(p.totalBytes, p.estimated, p.fragIndex, p.fragCount) else 0L
                    val now = System.currentTimeMillis()
                    if (now - lastUi > 400) {
                        lastUi = now
                        VideoJobs.update(jobId) {
                            if (it.status == "Cancelled") it else it.copy(
                                percent = VideoProgress.percent(it.percent, p?.percent ?: pct, p?.fragCount ?: 0),
                                eta = if (p != null && p.etaSec >= 0) p.etaSec else eta,
                                speed = p?.speedBps ?: it.speed,
                                total = if (shownTotal > 0) shownTotal else it.total,
                                totalEstimated = if (shownTotal > 0) p?.estimated == true else it.totalEstimated,
                                part = if (p != null && p.fragCount > 0) p.fragIndex else it.part,
                                parts = if (p != null && p.fragCount > 0) p.fragCount else it.parts,
                                // Item 180: a late download-progress line after "[Merger]" must not
                                // wipe "Merging to MP4…" (yt-dlp's fragment threads can report late).
                                message = MergeStatus.fromYtLine(line).ifBlank {
                                    if (merge.isMerging()) MergeStatus.MERGING else ""
                                },
                            )
                        }
                    }
                }
                // Bug 152: a leftover file from an earlier attempt must not be taken as finished.
                if (outputName.isNotBlank()) VideoFinalizer.prepareTarget(File(dir, File(outputName).name), YtDlp::remuxToMp4)
                val downloaded = try {
                    YtDlp.download(useUrl, format, dir, processId = jobId, referer = useReferer, userAgent = ua, cookie = useCookie,
                        title = title, limitBps = limit, outputName = outputName,
                        mergeProgressFile = if (isAudio) null else mergeFile, onProgress = ::progress)
                } catch (first: Throwable) {
                    retryViaBrowser(first, jobId, useUrl, format, dir, useReferer, ua, useCookie, title, outputName, limit, ::progress,
                        if (isAudio) null else mergeFile)
                }
                // Bug 152: Done only once the file is a complete video (raw MPEG-TS is remuxed to MP4 first).
                // Item 180: this sets "Merging to MP4…" even when nothing needs remuxing; the percentage
                // only appears when BDDM's own ffmpeg really runs (remux callback below).
                VideoJobs.update(jobId) { if (it.status == "Cancelled") it else it.copy(message = MergeStatus.MERGING, speed = 0.0, eta = 0, mergePercent = -1f) }
                val file = VideoFinalizer.finish(downloaded) { src, dst ->
                    if (!isAudio) merge.onOwnRemux(src)
                    YtDlp.remuxToMp4(src, dst, if (isAudio) null else mergeFile)
                }

                YtDlpErrors.cleanupLeftovers(file)
                if (VideoJobs.get(jobId)?.status == "Cancelled") return
                VideoJobs.update(jobId, persistNow = true) {
                    it.copy(status = "Done", percent = 100f, speed = 0.0, eta = 0, file = file.absolutePath,
                        total = if (file.length() > 0) file.length() else it.total, totalEstimated = false,
                        title = file.nameWithoutExtension.ifBlank { it.title }, message = "", errorDetail = "",
                        mergePercent = -1f)
                }
                // Item 151: a video started before its title was known gets its real name now (if it has arrived).
                Downloads.applyEarlyTitle(jobId)
                val shownFile = VideoJobs.get(jobId)?.file?.takeIf { it.isNotBlank() }?.let { File(it) } ?: file
                scanFile(shownFile.absolutePath)
                if (BDDMApp.instance.prefs.notifications) notify(jobId.hashCode(), shownFile.name, "Video download finished")
                return
            } catch (t: Throwable) {
                if (VideoJobs.get(jobId)?.status == "Cancelled") return
                val captured = t as? YtDlpDownloadException
                val full = captured?.detail ?: (t.message ?: "Download failed")
                val raw = captured?.short ?: YtDlpErrors.shortMessage(full)
                val blocked = isBlockedDownload(raw) || raw == BrowserAuth.staleStreamMessage()
                // Bug 153: when every Referer was refused, say what is really going on instead of "expired".
                val msg = if (blocked && allRefused) Referers.ONLY_OWN_PLAYER else if (isBlockedDownload(raw)) BrowserAuth.staleStreamMessage() else raw
                // Bug 156: Show details gets stdout+stderr (last 150 lines) already built by YtDlp.download.
                val detail = captured?.detail ?: YtDlpErrors.report("", full, dir, outputName.ifBlank { title })
                if (attempt < maxAttempts) {
                    // Bug 109: a transient first-attempt failure is retried automatically.
                    attempt++
                    VideoJobs.update(jobId) { it.copy(message = "Retrying in a moment… ($msg)", errorDetail = detail, speed = 0.0) }
                    delay(2500L * attempt)
                    continue
                }
                VideoJobs.update(jobId, persistNow = true) { it.copy(status = "Error", message = msg, errorDetail = detail, speed = 0.0) }
                if (BDDMApp.instance.prefs.notifications) notify(jobId.hashCode(), "Video download failed", msg)
                return
            } finally {
                // Item 180: stop polling and remove this job's ffmpeg progress file.
                mergePoller?.let { stopMergePoller(it) }
                merge.cleanup()
            }
        }
    }

    override fun onDestroy() {
        running = false
        loopJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun isBlockedDownload(msg: String): Boolean {
        val m = msg.lowercase()
        return m.contains("no m3u") || m.contains("m3u header") || m.contains("http error 403") ||
            m.contains("cloudflare") || m.contains("unsupported url") || m.contains("just a moment")
    }

    /** Item 129/131: if yt-dlp is blocked, recapture a fresh stream or fetch the playlist through the WebView. */
    private suspend fun retryViaBrowser(
        first: Throwable, jobId: String, url: String, format: String, dir: File,
        referer: String, ua: String, cookie: String, title: String, outputName: String, limit: Long,
        progress: (Float, Long, String) -> Unit,
        mergeProgressFile: File? = null,
    ): File {
        val msg = first.message.orEmpty()
        val fresh = BrowserAuth.preferredStream(MediaDetector.all.value.values.flatten(), url)?.url
        if (!fresh.isNullOrBlank() && fresh != url) {
            VideoJobs.update(jobId) { it.copy(message = "Retrying with a fresh link…") }
            try {
                return YtDlp.download(fresh, format, dir, processId = jobId, referer = referer, userAgent = ua,
                    cookie = BrowserAuth.cookieHeader(fresh, referer), title = title, limitBps = limit, outputName = outputName, mergeProgressFile = mergeProgressFile, onProgress = progress)
            } catch (_: Throwable) { }
        }
        if (YtDlp.isHlsOrDash(url) || msg.contains("no m3u", true) || msg.contains("403") || msg.contains("cloudflare", true)) {
            VideoJobs.update(jobId) { it.copy(message = "Trying the browser session…") }
            val body = try { StreamCatcher.fetchText(url, referer, ua) } catch (_: Throwable) { null }
            if (!body.isNullOrBlank() && BrowserAuth.isPlaylistBody(body)) {
                val tmp = File(dir, "bddm-live-$jobId.m3u8")
                tmp.writeText(HlsParser.absolutize(body, url))
                try {
                    return YtDlp.download(tmp.absolutePath, format, dir, processId = jobId, referer = referer, userAgent = ua,
                        cookie = cookie, title = title, limitBps = limit, outputName = outputName, mergeProgressFile = mergeProgressFile, onProgress = progress)
                } finally {
                    try { tmp.delete() } catch (_: Exception) {}
                }
            }
        }
        if (!YtDlp.looksLikeMedia(url) && !YtDlp.isSitePage(url)) {
            val caught = try { StreamCatcher.capture(url, referer, ua) } catch (_: Throwable) { null }
            if (!caught.isNullOrBlank()) {
                return YtDlp.download(caught, format, dir, processId = jobId, referer = referer, userAgent = ua,
                    cookie = BrowserAuth.cookieHeader(caught, referer), title = title, limitBps = limit, outputName = outputName, mergeProgressFile = mergeProgressFile, onProgress = progress)
            }
        }
        if (isBlockedDownload(msg) || BrowserAuth.looksBlockedOrExpired(msg, 0)) {
            throw java.io.IOException(BrowserAuth.staleStreamMessage())
        }
        throw first
    }

    companion object {
        @Volatile var running = false
        const val NOTIF_ID = 1
        const val ACTION_VIDEO = "com.shekh.bddm.VIDEO"
        const val ACTION_KICK = "com.shekh.bddm.KICK"
        const val ACTION_CANCEL = "com.shekh.bddm.VIDEO_CANCEL"
        const val EXTRA_URL = "url"
        const val EXTRA_FORMAT = "format"
        const val EXTRA_DIR = "dir"
        const val EXTRA_TITLE = "title"
        const val EXTRA_REFERER = "referer"
        const val EXTRA_COOKIE = "cookie"
        const val EXTRA_UA = "ua"
        const val EXTRA_JOB_ID = "job_id"
        const val EXTRA_NAME = "starting_name"

        /** Item 180: one small thread polls ffmpeg's merge progress files. */
        private val mergePollers = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "bddm-merge-progress").apply { isDaemon = true }
        }
    }
}

/** Item 123: what the notification says the moment a download is tapped. Pure for tests. */
object StartStatus {
    const val STARTING_TITLE = "Starting download…"

    fun forKick(name: String?, last: DownloadService.Status?): DownloadService.Status = when {
        !name.isNullOrBlank() -> DownloadService.Status(STARTING_TITLE, name, -1, 1, 0)
        last != null -> last
        else -> DownloadService.Status("Starting…", "", -1, 0, 0)
    }
}
