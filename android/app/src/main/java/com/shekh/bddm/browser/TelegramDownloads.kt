package com.shekh.bddm.browser

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import com.shekh.bddm.BDDMApp
import com.shekh.bddm.data.PendingDownload
import com.shekh.bddm.data.TelegramStream
import com.shekh.bddm.data.UniqueFileNames
import com.shekh.bddm.data.VideoJob
import com.shekh.bddm.data.VideoJobs
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Item 208: downloads Telegram Web videos (web.telegram.org/k/stream/... and the other virtual
 * stream addresses). These links only work inside the Telegram Web page, where its Service Worker
 * answers them; fetched from outside, Telegram's server answers HTTP 302. So the Telegram Web tab
 * that owns the video reads it with the page's own fetch() in Range chunks, and the page hands each
 * chunk to the app (the same idea as the blob:/data: saves of item 185). The app appends chunks to a
 * partial file on disk, so a large video is never held in memory, and shows the download in the
 * Downloads list with progress, Pause / Resume and Cancel.
 */
object TelegramDownloads {
    const val BRIDGE_NAME = "BDDMTelegram"
    private const val CHUNK = 1024 * 1024
    private const val STALL_MS = 60_000L
    private val main = Handler(Looper.getMainLooper())

    private val tabs = ConcurrentHashMap<String, WeakReference<WebView>>()

    fun register(tabId: String, wv: WebView) { tabs[tabId] = WeakReference(wv) }

    fun unregister(tabId: String) {
        tabs.remove(tabId)
        main.post { sessions.values.filter { it.tabId == tabId && it.running }.forEach { fail(it, TelegramStream.TAB_GONE_MESSAGE) } }
    }

    /** The tab started loading a new document: its running Telegram downloads lose the page. */
    fun pageStarted(tabId: String) {
        val list = sessions.values.filter { it.tabId == tabId && it.running }
        if (list.isEmpty()) return
        main.post { list.forEach { if (it.running) fail(it, TelegramStream.TAB_GONE_MESSAGE) } }
    }

    private class Session(
        val jobId: String,
        val token: String,
        val part: File,
    ) {
        @Volatile var tabId: String = ""
        @Volatile var wv: WebView? = null
        @Volatile var running = true
        @Volatile var last = System.currentTimeMillis()
        @Volatile var bytes = 0L
        @Volatile var total = 0L
        @Volatile var nextSeq = 0
        @Volatile var speedFrom = System.currentTimeMillis()
        @Volatile var speedBytes = 0L
        var raf: RandomAccessFile? = null
        val lock = Any()
    }

    private val sessions = ConcurrentHashMap<String, Session>() // token -> session

    private fun partDir(): File = File(BDDMApp.instance.filesDir, "telegram-parts").apply { mkdirs() }
    private fun partFor(jobId: String) = File(partDir(), "$jobId.part")

    private fun tell(ctx: Context, msg: String) {
        main.post { Toast.makeText(ctx.applicationContext, msg, Toast.LENGTH_LONG).show() }
    }

    // ------------------------------------------------------------ starting

    /** A download confirmed in a sheet (detected media, download listener, long press, pasted link). */
    fun startPending(ctx: Context, item: PendingDownload, later: Boolean) {
        if (later) {
            tell(ctx, "Telegram Web videos can't be saved for later. Open the video in the Telegram Web tab and download it from there.")
            return
        }
        val suggested = item.fileName.ifBlank { item.title }
        start(ctx, item.url, item.customName, suggested, item.sourceTabId, item.dir)
    }

    fun start(ctx: Context, url: String, customName: String, suggested: String, sourceTabId: String, dirPath: String) {
        val meta = TelegramStream.parse(url)
        val host = TelegramStream.hostOf(url)
        main.post {
            val found = findTab(host, sourceTabId)
            if (found == null) { tell(ctx, TelegramStream.NO_TAB_MESSAGE); return@post }
            val dup = VideoJobs.jobs.value.firstOrNull { it.format == TelegramStream.FORMAT && it.url == url && it.active }
            if (dup != null) { tell(ctx, "This Telegram Web video is already downloading."); return@post }
            val name = TelegramStream.chooseName(meta, customName, suggested)
            val dir = File(dirPath.ifBlank { BDDMApp.instance.prefs.downloadDirFile().absolutePath })
            val unique = UniqueFileNames.allocate(dir, name)
            val jobId = "tg" + System.nanoTime().toString(36)
            VideoJobs.add(
                VideoJob(
                    id = jobId, url = url, title = unique, status = "Downloading", format = TelegramStream.FORMAT,
                    dir = dir.absolutePath, outputName = unique, total = meta?.size ?: 0L,
                    message = "Downloading through the Telegram Web tab…",
                )
            )
            com.shekh.bddm.data.Downloads.kick(ctx, unique)
            begin(jobId, found.first, found.second, 0L)
            tell(ctx, "Downloading $unique. Keep the Telegram Web tab open.")
        }
    }

    /** Finds a live tab showing the same Telegram Web host: the tab that started it first, then any other. Main thread. */
    private fun findTab(host: String, preferred: String): Pair<String, WebView>? {
        fun ok(id: String): WebView? {
            val wv = tabs[id]?.get() ?: return null
            val u = try { wv.url } catch (_: Throwable) { null } ?: return null
            return if (TelegramStream.isTelegramHost(host) && TelegramStream.hostOf(u) == host) wv else null
        }
        if (preferred.isNotBlank()) ok(preferred)?.let { return preferred to it }
        for (id in tabs.keys) ok(id)?.let { return id to it }
        return null
    }

    private fun begin(jobId: String, tabId: String, wv: WebView, offset: Long) {
        val job = VideoJobs.get(jobId) ?: return
        val part = partFor(jobId)
        val token = UUID.randomUUID().toString().replace("-", "")
        val s = Session(jobId, token, part)
        s.tabId = tabId
        s.wv = wv
        s.total = job.total
        try {
            val raf = RandomAccessFile(part, "rw")
            val have = raf.length()
            val from = if (offset > 0) minOf(offset, have) else 0L
            raf.setLength(from)
            raf.seek(from)
            s.raf = raf
            s.bytes = from
            s.speedBytes = from
        } catch (e: Exception) {
            VideoJobs.update(jobId, persistNow = true) { it.copy(status = "Error", message = "Could not create the file for this download.") }
            return
        }
        sessions[token] = s
        VideoJobs.update(jobId, persistNow = true) {
            it.copy(status = "Downloading", message = "Downloading through the Telegram Web tab…", speed = 0.0,
                percent = if (it.total > 0) (s.bytes * 100f / it.total).coerceIn(0f, 100f) else 0f)
        }
        val call = SCRIPT + ";window.__bddmTgStart(" + JSONObject.quote(token) + "," + JSONObject.quote(job.url) + "," + s.bytes + "," + CHUNK + ");"
        wv.evaluateJavascript(call) { r ->
            if (r != "true") fail(s, "BDDM could not start the download in the Telegram Web tab. Reload the tab and tap Resume.")
        }
        watch(token)
    }

    private fun watch(token: String) {
        main.postDelayed({
            val s = sessions[token] ?: return@postDelayed
            if (!s.running) return@postDelayed
            if (System.currentTimeMillis() - s.last >= STALL_MS) {
                val alive = tabs[s.tabId]?.get() != null
                fail(s, if (alive) TelegramStream.STALLED_MESSAGE else TelegramStream.TAB_GONE_MESSAGE)
            } else watch(token)
        }, 10_000L)
    }

    // ------------------------------------------------------------ controls

    private fun sessionOf(jobId: String) = sessions.values.firstOrNull { it.jobId == jobId }

    private fun stopPage(s: Session, cmd: String) {
        val wv = s.wv ?: return
        main.post {
            try {
                wv.evaluateJavascript("window.__bddmTgControl && window.__bddmTgControl(" + JSONObject.quote(s.token) + "," + JSONObject.quote(cmd) + ");", null)
            } catch (_: Throwable) {}
        }
    }

    private fun closeFile(s: Session) {
        synchronized(s.lock) {
            try { s.raf?.fd?.sync() } catch (_: Exception) {}
            try { s.raf?.close() } catch (_: Exception) {}
            s.raf = null
        }
    }

    fun pause(jobId: String) {
        main.post {
            val s = sessionOf(jobId)
            if (s != null && s.running) {
                s.running = false
                sessions.remove(s.token)
                stopPage(s, "pause")
                closeFile(s)
            }
            VideoJobs.update(jobId, persistNow = true) { if (it.active) it.copy(status = "Paused", message = "Paused", speed = 0.0) else it }
        }
    }

    fun cancel(jobId: String) {
        main.post {
            val s = sessionOf(jobId)
            if (s != null) {
                s.running = false
                sessions.remove(s.token)
                stopPage(s, "stop")
                closeFile(s)
            }
            VideoJobs.update(jobId, persistNow = true) { if (it.status != "Done") it.copy(status = "Cancelled", message = "Cancelled", speed = 0.0) else it }
        }
    }

    /** Resume / Retry: continues from the bytes already saved, through a live Telegram Web tab. */
    fun resume(ctx: Context, jobId: String) {
        main.post {
            val job = VideoJobs.get(jobId) ?: return@post
            if (sessionOf(jobId) != null) return@post
            if (job.status == "Done") return@post
            val found = findTab(TelegramStream.hostOf(job.url), "")
            if (found == null) {
                VideoJobs.update(jobId, persistNow = true) { it.copy(status = "Error", message = TelegramStream.NO_TAB_MESSAGE, speed = 0.0) }
                tell(ctx, TelegramStream.NO_TAB_MESSAGE)
                return@post
            }
            val part = partFor(jobId)
            val have = if (part.isFile) part.length() else 0L
            com.shekh.bddm.data.Downloads.kick(ctx, job.title)
            begin(jobId, found.first, found.second, have)
        }
    }

    fun remove(jobId: String) {
        cancel(jobId)
        main.post { try { partFor(jobId).delete() } catch (_: Exception) {} }
        VideoJobs.remove(jobId)
        VideoJobs.get(jobId)?.let { j -> try { UniqueFileNames.release(File(j.dir), j.outputName) } catch (_: Exception) {} }
    }

    private fun fail(s: Session, message: String) {
        if (!s.running) return
        s.running = false
        sessions.remove(s.token)
        stopPage(s, "stop")
        closeFile(s)
        VideoJobs.update(s.jobId, persistNow = true) {
            if (it.active) it.copy(status = "Error", message = message, speed = 0.0, eta = 0) else it
        }
        tell(BDDMApp.instance, message)
    }

    // ------------------------------------------------------------ bridge

    class Bridge {
        /** The page asks before each chunk: "run" or "stop". */
        @JavascriptInterface
        fun state(token: String): String {
            val s = sessions[token] ?: return "stop"
            return if (s.running) "run" else "stop"
        }

        /** One chunk. Returns "ok" to continue, or "stop". */
        @JavascriptInterface
        fun chunk(token: String, seq: Int, offset: Long, status: Int, redirected: Boolean, contentRange: String?, contentType: String?, base64: String?): String {
            val s = sessions[token] ?: return "stop"
            if (!s.running) return "stop"
            try {
                val data = java.util.Base64.getDecoder().decode(base64.orEmpty())
                if (seq != s.nextSeq) { fail(s, "The Telegram Web video arrived out of order. Tap Resume."); return "stop" }
                if (offset != s.bytes) { fail(s, "The Telegram Web video arrived out of order. Tap Resume."); return "stop" }
                when (val step = TelegramStream.checkAnswer(status, redirected, contentRange, contentType, s.bytes, data.size, s.total)) {
                    is TelegramStream.Step.Fail -> { fail(s, step.message); return "stop" }
                    is TelegramStream.Step.End -> { finish(s); return "stop" }
                    is TelegramStream.Step.Write -> {
                        var skip = step.skip
                        var keep = step.keep
                        if (step.whole) {
                            skip = s.bytes.coerceAtMost(data.size.toLong()).toInt()
                            keep = data.size - skip
                        }
                        if (keep > 0) {
                            synchronized(s.lock) {
                                val raf = s.raf ?: throw java.io.IOException("closed")
                                raf.write(data, skip, keep)
                            }
                            s.bytes += keep
                        }
                        s.nextSeq++
                        if (step.total > 0) s.total = step.total
                        s.last = System.currentTimeMillis()
                        progress(s)
                        if (step.whole) {
                            if (s.bytes <= 0L) { fail(s, TelegramStream.REDIRECT_MESSAGE); return "stop" }
                            finish(s); return "stop"
                        }
                        if (keep == 0 && s.total > 0 && s.bytes >= s.total) { finish(s); return "stop" }
                    }
                }
                return "ok"
            } catch (e: Throwable) {
                fail(s, "Could not save the Telegram Web video: " + (e.message ?: "write failed"))
                return "stop"
            }
        }

        @JavascriptInterface
        fun done(token: String) {
            val s = sessions[token] ?: return
            if (!s.running) return
            finish(s)
        }

        @JavascriptInterface
        fun fail(token: String, message: String?) {
            val s = sessions[token] ?: return
            val m = message.orEmpty()
            val msg = when {
                m.contains("302") || m.contains("redirect", true) -> TelegramStream.REDIRECT_MESSAGE
                m.isBlank() -> "The Telegram Web video could not be downloaded."
                else -> "The Telegram Web video could not be downloaded: $m"
            }
            fail(s, msg)
        }
    }

    private fun progress(s: Session) {
        val now = System.currentTimeMillis()
        val dt = now - s.speedFrom
        var speed = -1.0
        if (dt >= 700) {
            speed = (s.bytes - s.speedBytes) * 1000.0 / dt
            s.speedFrom = now
            s.speedBytes = s.bytes
        }
        val total = s.total
        val bytes = s.bytes
        VideoJobs.update(s.jobId) {
            if (!it.active) it else it.copy(
                status = "Downloading",
                total = if (total > 0) total else it.total,
                percent = if (total > 0) (bytes * 100f / total).coerceIn(0f, 100f) else 0f,
                speed = if (speed >= 0) speed else it.speed,
                eta = if (speed > 0 && total > bytes) ((total - bytes) / speed).toLong() else 0L,
            )
        }
    }

    private fun finish(s: Session) {
        if (!s.running) return
        s.running = false
        sessions.remove(s.token)
        closeFile(s)
        val job = VideoJobs.get(s.jobId)
        if (job == null) { try { s.part.delete() } catch (_: Exception) {}; return }
        if (s.bytes <= 0L || !s.part.isFile || s.part.length() <= 0L) {
            VideoJobs.update(s.jobId, persistNow = true) { it.copy(status = "Error", message = "Telegram Web sent an empty video. Open the video in the Telegram Web tab and tap Resume.", speed = 0.0) }
            return
        }
        if (s.total > 0 && s.bytes < s.total) {
            VideoJobs.update(s.jobId, persistNow = true) { it.copy(status = "Error", message = "The Telegram Web video stopped early. Tap Resume to continue.", speed = 0.0) }
            return
        }
        Thread {
            val saved = try { savePart(job, s.part) } catch (_: Throwable) { null }
            try { UniqueFileNames.release(File(job.dir), job.outputName) } catch (_: Exception) {}
            if (saved != null) {
                val savedName = saved.name
                val savedPath = saved.absolutePath
                val savedLen = saved.length()
                VideoJobs.update(s.jobId, persistNow = true) {
                    it.copy(status = "Done", percent = 100f, message = "", file = savedPath, outputName = savedName,
                        title = savedName, total = savedLen, speed = 0.0, eta = 0)
                }
                try { s.part.delete() } catch (_: Exception) {}
                tell(BDDMApp.instance, "Saved $savedName")
            } else {
                VideoJobs.update(s.jobId, persistNow = true) { it.copy(status = "Error", message = "Could not save the video into the download folder.", speed = 0.0) }
            }
        }.start()
    }

    /** Moves the finished partial file into the download folder (direct write, or MediaStore on Android 10+). */
    private fun savePart(job: VideoJob, part: File): File? {
        val dir = File(job.dir.ifBlank { BDDMApp.instance.prefs.downloadDirFile().absolutePath })
        val wanted = job.outputName.ifBlank { "telegram_video.mp4" }
        try {
            dir.mkdirs()
            val target = File(dir, wanted)
            if (!target.exists() || target.length() == 0L) {
                if (!part.renameTo(target)) {
                    part.inputStream().use { i -> target.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                }
                if (target.isFile && target.length() > 0) {
                    try { MediaScannerConnection.scanFile(BDDMApp.instance, arrayOf(target.absolutePath), null, null) } catch (_: Exception) {}
                    return target
                }
            }
        } catch (_: Exception) { }
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = BDDMApp.instance.contentResolver
            val mime = if (wanted.endsWith(".webm")) "video/webm" else "video/mp4"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, wanted)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BDDM")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { o -> part.inputStream().use { it.copyTo(o, 256 * 1024) } } ?: return null
            } catch (_: Exception) {
                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                return null
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            val finalName = try {
                resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            } catch (_: Exception) { null } ?: wanted
            val f = File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "BDDM"), finalName)
            try { MediaScannerConnection.scanFile(BDDMApp.instance, arrayOf(f.absolutePath), null, null) } catch (_: Exception) {}
            return f
        }
        return null
    }

    // ------------------------------------------------------------ page script

    /**
     * Runs in the WebView's main world, so fetch() here is the page's own fetch and goes through
     * Telegram Web's Service Worker. Reads Range chunks and hands each to BDDMTelegram.
     */
    const val SCRIPT = """
(function(){
  if (window.__bddmTgStart) return;
  var pageFetch = window.fetch.bind(window);
  var jobs = {};
  function b64(u8){
    var s = '', step = 0x8000;
    for (var i = 0; i < u8.length; i += step) s += String.fromCharCode.apply(null, u8.subarray(i, Math.min(u8.length, i + step)));
    return btoa(s);
  }
  function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
  function isStream(u){
    try {
      var x = new URL(u, location.href);
      if (x.origin !== location.origin) return false;
      var p = x.pathname.toLowerCase();
      return p.indexOf('/k/stream/') === 0 || p.indexOf('/stream/') === 0 || p.indexOf('/a/progressive/') === 0 ||
        p.indexOf('/z/progressive/') === 0 || p.indexOf('/progressive/') === 0;
    } catch(e){ return false; }
  }
  window.__bddmTgControl = function(token, cmd){ var j = jobs[token]; if (j) j.cmd = cmd; };
  window.__bddmTgStart = function(token, url, startOffset, chunkSize){
    var B = window.BDDMTelegram;
    if (!B || !isStream(url)) return false;
    if (jobs[token]) return true;
    var job = { cmd: 'run' };
    jobs[token] = job;
    function stopped(){
      if (job.cmd !== 'run') return true;
      var st = 'stop';
      try { st = B.state(token); } catch(e){ st = 'stop'; }
      if (st !== 'run') { job.cmd = st; return true; }
      return false;
    }
    function fail(m){ try { B.fail(token, String(m || 'failed')); } catch(e){} }
    (async function(){
      var offset = Number(startOffset) || 0, total = 0, seq = 0, zero = 0;
      var CH = Math.max(65536, Number(chunkSize) || 1048576);
      try {
        while (true) {
          if (stopped()) return;
          if (total > 0 && offset >= total) break;
          var end = offset + CH - 1;
          if (total > 0 && end > total - 1) end = total - 1;
          var resp = null, lastErr = null;
          for (var attempt = 0; attempt <= 3; attempt++) {
            if (stopped()) return;
            try {
              resp = await pageFetch(url, { method: 'GET', credentials: 'include', headers: { Range: 'bytes=' + offset + '-' + end } });
              if (resp.type === 'opaqueredirect' || resp.redirected || (resp.status >= 300 && resp.status < 400) || resp.status === 0) { fail('HTTP 302'); return; }
              if (resp.status === 206 || resp.status === 200 || resp.status === 416) { lastErr = null; break; }
              if (resp.status >= 500 || resp.status === 429) { lastErr = 'HTTP ' + resp.status; }
              else { fail('HTTP ' + resp.status); return; }
            } catch(e) {
              lastErr = (e && e.message) || String(e);
            }
            if (attempt < 3) await sleep(600 * (attempt + 1));
          }
          if (lastErr || !resp) { fail(lastErr || 'no response'); return; }
          if (stopped()) return;
          var cr = resp.headers.get('content-range') || '';
          var ct = resp.headers.get('content-type') || '';
          var buf = new Uint8Array(await resp.arrayBuffer());
          if (stopped()) return;
          if (resp.status === 416) {
            B.chunk(token, seq, offset, 416, false, cr, ct, '');
            return;
          }
          if (buf.byteLength === 0 && resp.status === 206) {
            zero++;
            if (zero > 3) { fail('Telegram Web stopped sending the video'); return; }
            await sleep(500 * zero);
            continue;
          }
          zero = 0;
          var sentOffset = offset;
          var r = B.chunk(token, seq, sentOffset, resp.status, false, cr, ct, b64(buf));
          if (r !== 'ok') return;
          seq++;
          if (resp.status === 200) return;
          var m = /^bytes\s+(\d+)-(\d+)\/(\d+|\*)/i.exec(cr);
          if (m) {
            var cs = parseInt(m[1], 10), ce = parseInt(m[2], 10);
            if (m[3] !== '*') total = parseInt(m[3], 10) || total;
            if (ce < cs) { fail('Telegram Web sent an empty part'); return; }
            offset = Math.max(offset + 1, ce + 1);
          } else {
            offset += buf.byteLength;
          }
        }
        if (!stopped()) B.done(token);
      } catch(e) {
        fail((e && e.message) || String(e));
      } finally {
        delete jobs[token];
      }
    })();
    return true;
  };
})();
"""
}
