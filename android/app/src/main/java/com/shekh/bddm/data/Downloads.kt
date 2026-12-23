package com.shekh.bddm.data

import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import android.webkit.WebSettings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.shekh.bddm.service.DownloadService

object Downloads {
    /**
     * Regular file download on the multi-part engine (item 108). Headers carry the browser's
     * cookies/referer/user agent so links that need the browser session still work.
     */
    fun startHttp(url: String, later: Boolean, fileName: String = "", headers: Map<String, String> = emptyMap(), ctx: Context = com.shekh.bddm.BDDMApp.instance, dirPath: String = ""): String? {
        // Item 208: a pasted Telegram Web stream link.
        if (TelegramStream.isStreamUrl(url)) {
            if (later) com.shekh.bddm.browser.TelegramDownloads.startPending(ctx, PendingDownload(url = url.trim(), title = fileName, fileName = fileName, dir = dirPath), true)
            else com.shekh.bddm.browser.TelegramDownloads.start(ctx, url.trim(), fileName, "", "", dirPath)
            return null
        }
        val direct = GoogleDrive.directUrl(url.trim())
        // Item 123: the notification appears the moment the download is tapped.
        if (!later) kick(ctx, fileName.ifBlank { DownloadNames.fromUrl(direct) })
        val page = headers["Referer"].orEmpty()
        val h = HashMap(BrowserAuth.complete(direct, page, headers))
        val dir = java.io.File(dirPath.ifBlank { com.shekh.bddm.BDDMApp.instance.prefs.downloadDirFile().absolutePath })
        val unique = if (fileName.isNotBlank()) UniqueFileNames.allocate(dir, fileName) else fileName
        val id = try {
            EngineHolder.engine?.addWithHeaders(direct, dir.absolutePath,
                unique, org.json.JSONObject(h as Map<*, *>).toString())
        } catch (_: Exception) { null }
        if (id != null) {
            if (later) EngineHolder.engine?.pause(id) else NetworkWatcher.holdIfNeeded(id)
        }
        EngineHolder.refresh()
        return id
    }

    /** Starts whatever the confirmation sheet holds. */
    fun startPending(ctx: Context, item: PendingDownload, later: Boolean) {
        // Item 208: Telegram Web stream links are read by the Telegram Web tab itself.
        if (TelegramStream.isStreamUrl(item.url)) {
            com.shekh.bddm.browser.TelegramDownloads.startPending(ctx, item, later)
            return
        }
        when (item.kind) {
            PendingDownload.Kind.Video -> startVideo(ctx, item, later)
            else -> startHttp(item.url, later, item.customName.ifBlank { item.fileName },
                item.headers + (if (item.referer.isNotBlank()) mapOf("Referer" to item.referer) else emptyMap()), ctx, item.dir)
        }
    }

    /** Makes sure the foreground service is running to show progress; it stops itself when idle (bug 113). */
    fun kick(ctx: Context, startingName: String? = null) {
        try {
            val i = Intent(ctx, DownloadService::class.java).setAction(DownloadService.ACTION_KICK)
            if (!startingName.isNullOrBlank()) i.putExtra(DownloadService.EXTRA_NAME, startingName)
            ContextCompat.startForegroundService(ctx, i)
        } catch (_: Exception) { }
    }

    /** Item 47: hand a link to Android's own download manager when BDDM's engine cannot fetch it. */
    fun systemFallback(ctx: Context, url: String, fileName: String = ""): Boolean {
        // Item 208: Android's downloader gets the same HTTP 302 for Telegram Web stream links.
        if (TelegramStream.isStreamUrl(url)) {
            com.shekh.bddm.browser.TelegramDownloads.start(ctx, url.trim(), "", fileName, "", "")
            return true
        }
        return try {
            val dm = ctx.getSystemService(android.app.DownloadManager::class.java) ?: return false
            val name = fileName.ifBlank { android.webkit.URLUtil.guessFileName(url, null, null) }
            val r = android.app.DownloadManager.Request(android.net.Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, "BDDM/$name")
            try { CookieManager.getInstance().getCookie(url)?.let { r.addRequestHeader("Cookie", it) } } catch (_: Throwable) {}
            try { r.addRequestHeader("User-Agent", FilterEngine.chromeLikeUa(WebSettings.getDefaultUserAgent(ctx))) } catch (_: Throwable) {}
            dm.enqueue(r)
            true
        } catch (_: Exception) { false }
    }

    /** Returns the new job's id, or null when nothing was started (saved for later). */
    fun startVideo(ctx: Context, item: PendingDownload, later: Boolean, titlePending: Boolean = false): String? {
        if (later) {
            LaterStore.add(item)
            return null
        }
        LaterStore.remove(item.url)
        val dir = java.io.File(item.dir.ifBlank { com.shekh.bddm.BDDMApp.instance.prefs.downloadDirFile().absolutePath })
        val ext = if (item.qualityId.startsWith("audio:")) "mp3" else "mp4"
        kick(ctx, item.customName.ifBlank { item.title })
        val headers = BrowserAuth.complete(item.url, item.referer, item.headers)
        val wanted = if (item.customName.isNotBlank()) DownloadNames.withExtension(item.customName, ext)
            else UniqueFileNames.suggested(item.title, item.url, ext = ext)
        val name = UniqueFileNames.allocate(dir, wanted)
        val jobId = "v" + System.nanoTime().toString(36)
        VideoJobs.add(
            VideoJob(
                id = jobId, url = item.url, title = (if (item.customName.isNotBlank()) name.substringBeforeLast('.') else item.title).ifBlank { item.title }.ifBlank { name },
                referer = item.referer.ifBlank { headers["Referer"].orEmpty() }, format = item.qualityId,
                dir = dir.absolutePath, outputName = name,
                cookie = headers["Cookie"].orEmpty(),
                userAgent = headers["User-Agent"].orEmpty(),
                origin = headers["Origin"].orEmpty(),
                titlePending = titlePending,
            )
        )
        kick(ctx)
        return jobId
    }

    private val earlyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Item 151: the early button in Add download. Starts the video now (before its details are read), then waits
     * for the details in the background (the same yt-dlp run the sheet already started, not a second one) and
     * gives the download its real title. One tap = one download.
     */
    fun startEarly(ctx: Context, url: String, site: LinkPaste.Site) {
        val offer = EarlyDownload.offer(site)
        val id = startVideo(
            ctx,
            PendingDownload(url = url, title = "", subtitle = site.label, kind = PendingDownload.Kind.Video, qualityId = offer.qualityId),
            later = false, titlePending = true,
        ) ?: return
        VideoJobs.update(id) { it.copy(title = it.outputName.substringBeforeLast('.').ifBlank { it.title }) }
        earlyScope.launch {
            val title = try { YtDlp.probe(url).title } catch (_: Throwable) { "" }
            if (title.isNotBlank() && title != url) {
                VideoJobs.update(id) { if (!it.titlePending) it else it.copy(infoTitle = title, title = if (it.active) title else it.title) }
            }
            applyEarlyTitle(id)
        }
    }

    /** Renames a finished early download to its real title (once it is Done and the title is known). */
    @Synchronized
    fun applyEarlyTitle(jobId: String) {
        val j = VideoJobs.get(jobId) ?: return
        if (!j.titlePending || j.status != "Done" || j.file.isBlank()) return
        val title = j.infoTitle.ifBlank { YtDlp.probeCache.get(j.url)?.title.orEmpty() }
        if (title.isBlank()) return
        val old = java.io.File(j.file)
        val renamed = EarlyDownload.renameFinished(old, title, j.url)
        VideoJobs.update(jobId, persistNow = true) {
            if (renamed == null) it.copy(titlePending = false, title = it.title)
            else it.copy(titlePending = false, file = renamed.absolutePath, outputName = renamed.name, title = renamed.nameWithoutExtension)
        }
        if (renamed != null) RenamedFiles.scan(old.absolutePath, renamed.absolutePath)
    }

    /** Reads the available qualities in the background and updates the queued item in place. */
    fun enrichAsync(scope: CoroutineScope, url: String, referer: String = "") {
        markLoading(url, true)
        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) { YtDlp.probe(url, referer) }
                val cur = PendingQueue.items.value.toMutableList()
                val i = cur.indexOfFirst { it.url == url }
                if (i >= 0) {
                    val old = cur[i]
                    cur[i] = old.copy(
                        title = info.title.ifBlank { old.title },
                        formats = info.formats,
                        subtitle = info.site.ifBlank { old.subtitle },
                        thumb = info.thumb.ifBlank { old.thumb },
                        loading = false,
                    )
                    PendingQueue.update(cur)
                }
            } catch (_: Throwable) {
                markLoading(url, false)
            }
        }
    }

    private fun markLoading(url: String, v: Boolean) {
        val cur = PendingQueue.items.value.toMutableList()
        val i = cur.indexOfFirst { it.url == url }
        if (i >= 0) { cur[i] = cur[i].copy(loading = v); PendingQueue.update(cur) }
    }
}
