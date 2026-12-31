package com.shekh.bddm.data

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read

data class VideoFormat(
    val id: String,
    val label: String,
    val note: String,
    val size: Long,
    val ext: String,
    val isAudio: Boolean,
)

data class VideoInfo(
    val url: String,
    val title: String,
    val site: String,
    val duration: String,
    val thumb: String,
    val formats: List<VideoFormat>,
    val durationSec: Double = 0.0,
    val heights: List<Pair<Int, Long>> = emptyList(),  // (height, approx size incl. audio) of video formats
    val audioSize: Long = 0,                            // approx size of the best audio-only stream
    val shortSides: Map<Int, Int> = emptyMap(),         // height -> shorter side (so a 576x1024 clip reads "576p")
)

object YtDlp {
    /** Item 137: 8–16 parallel HLS segments; 12 was 2.6x faster than 1 on a real 64-part stream. */
    const val CONCURRENT_FRAGMENTS = 12
    @Volatile var ready = false
    @Volatile var initError: String? = null
    @Volatile var version: String = ""
    private val initDone = CountDownLatch(1)
    /**
     * Bug 109: the self-update replaced yt-dlp's files while the first download/probe was
     * running, so the first attempt failed and Retry worked. Downloads and probes now hold
     * the read lock; the update only runs when it can take the write lock (nothing running).
     */
    private val useLock = ReentrantReadWriteLock()
    @Volatile var updating = false
        private set

    /** Extracts yt-dlp/ffmpeg off the main thread, then refreshes yt-dlp at most twice a day. */
    fun initAsync(app: Context) {
        Thread {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                ready = true
            } catch (t: Throwable) {
                ready = false
                initError = t.message ?: t.javaClass.simpleName
            } finally {
                initDone.countDown()
            }
            if (ready) {
                try { version = YoutubeDL.version(app) ?: "" } catch (_: Throwable) {}
                try {
                    val sp = app.getSharedPreferences("bddm_ytdlp", Context.MODE_PRIVATE)
                    val last = sp.getLong("updated", 0L)
                    if (System.currentTimeMillis() - last > 12 * 3600 * 1000L) {
                        val w = useLock.writeLock()
                        if (w.tryLock(2, TimeUnit.SECONDS)) {
                            try {
                                updating = true
                                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE)
                                sp.edit().putLong("updated", System.currentTimeMillis()).apply()
                                version = YoutubeDL.version(app) ?: version
                            } finally {
                                updating = false
                                w.unlock()
                            }
                        }
                    }
                } catch (_: Throwable) { /* offline or blocked: keep the bundled build */ }
            }
        }.start()
    }

    /** Blocks (off the main thread!) until init finished or the timeout passes. */
    fun await(timeoutMs: Long = 25000): Boolean {
        try { initDone.await(timeoutMs, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        return ready
    }

    fun statusText(): String = when {
        ready -> "Ready" + if (version.isNotBlank()) " (yt-dlp $version)" else ""
        initError != null -> "Not available: $initError"
        else -> "Starting…"
    }

    private val siteHosts = listOf(
        "youtube.com", "youtu.be", "tiktok.com", "instagram.com", "facebook.com",
        "fb.watch", "fb.com", "x.com", "twitter.com", "vimeo.com", "reddit.com",
        "twitch.tv", "dailymotion.com", "bilibili.com", "vk.com", "rumble.com",
        "streamable.com", "pinterest.com", "linkedin.com", "threads.net",
    )

    fun isSitePage(url: String): Boolean {
        val h = AdBlocker.hostOf(url) ?: return false
        return siteHosts.any { h == it || h.endsWith(".$it") }
    }

    fun looksLikeMedia(url: String): Boolean {
        val u = url.lowercase().substringBefore('?')
        return listOf(".mp4", ".webm", ".mkv", ".m4v", ".mov", ".m3u8", ".mpd", ".m4a", ".mp3", ".aac").any { u.endsWith(it) }
    }

    fun isHlsOrDash(url: String): Boolean {
        val u = url.lowercase().substringBefore('?')
        return u.endsWith(".m3u8") || u.endsWith(".mpd") || u.contains(".m3u8") || u.contains(".mpd")
    }

    private fun applyHeaders(
        req: YoutubeDLRequest,
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        cookiesFile: File? = null,
        origin: String = "",
    ) {
        if (referer.isNotBlank()) req.addOption("--referer", referer)
        // Site extractors (YouTube, TikTok, ...) manage their own headers; only help generic/embedded URLs.
        if (isSitePage(url)) {
            // Item 202: pass browser cookies to TikTok if the user is signed in inside BDDM.
            if (TikTokFallback.isTikTokUrl(url) && cookiesFile != null && cookiesFile.exists() && cookiesFile.length() > 0) {
                req.addOption("--cookies", cookiesFile.absolutePath)
            }
            return
        }
        val ua = userAgent.ifBlank { BrowserAuth.browserUserAgent() }
        if (ua.isNotBlank()) req.addOption("--user-agent", ua)
        val org = origin.ifBlank { BrowserAuth.originOf(referer.ifBlank { url }) }
        if (org.isNotBlank()) req.addOption("--add-header", "Origin:$org")
        if (cookiesFile != null && cookiesFile.exists() && cookiesFile.length() > 0) {
            req.addOption("--cookies", cookiesFile.absolutePath)
        } else if (cookie.isNotBlank()) {
            req.addOption("--add-header", "Cookie:$cookie")
        }
    }

    /** Item 143: one yt-dlp run per video per session; parallel asks share the run. */
    val probeCache = ProbeCache<VideoInfo>()

    fun probe(url: String, referer: String = "", userAgent: String = "", cookie: String = ""): VideoInfo =
        probeCache.getOrLoad(url, keep = { it.formats.isNotEmpty() || it.title.isNotBlank() }) {
            probeUncached(url, referer, userAgent, cookie)
        }

    private fun probeUncached(url: String, referer: String, userAgent: String, cookie: String): VideoInfo {
        if (!await()) throw IllegalStateException(initError ?: "yt-dlp is not ready")
        val jar = if (TikTokFallback.isTikTokUrl(url)) {
            try {
                BrowserAuth.writeCookiesFile(
                    listOf(url, referer).filter { it.startsWith("http") },
                    File(com.shekh.bddm.BDDMApp.instance.cacheDir, ".bddm-probe-cookies-${System.nanoTime()}.txt")
                )
            } catch (_: Throwable) { null }
        } else null
        try {
            val req = YoutubeDLRequest(url)
            applyHeaders(req, url, referer, userAgent, cookie, jar)
            req.addOption("-J")
            req.addOption("--no-playlist")
            req.addOption("--no-warnings")
            req.addOption("--skip-download")
            req.addOption("--socket-timeout", "20")
            val out = useLock.read { YoutubeDL.getInstance().execute(req, null, null) }
            return withTikTokOriginal(parseInfo(out.out ?: out.err ?: "{}", url), url)
        } catch (first: Throwable) {
            if (first is InterruptedException || first is YoutubeDL.CanceledException) throw first
            // Item 202: TikTok web pages gate sensitive/age-restricted posts behind a login wall.
            if (TikTokFallback.shouldFallback(url, first.message.orEmpty())) {
                val fallback = try { TikTokFallback.probe(url) } catch (_: Throwable) { null }
                if (fallback != null) return withTikTokOriginal(fallback, url)
                // Item 220: even when no other source answers, the original file alone can still be offered.
                val orig = try { TikTokOriginal.lookup(url) } catch (_: Throwable) { null }
                if (orig != null) {
                    val id = TikTokFallback.extractVideoId(url).orEmpty()
                    val bare = VideoInfo(url, if (id.isNotBlank()) "TikTok video $id" else "TikTok video", "TikTok", "", "", emptyList())
                    return TikTokOriginal.merge(bare, orig)
                }
            }
            throw first
        } finally {
            try { jar?.delete() } catch (_: Exception) {}
        }
    }

    /** Turns yt-dlp's `-J` output into [VideoInfo] (item 115: sizes include the audio track that gets merged in). */
    fun parseInfo(json: String, url: String): VideoInfo {
        val start = json.indexOf('{')
        val obj = JSONObject(if (start >= 0) json.substring(start) else json)
        val title = obj.optString("title").ifBlank { url }
        val site = obj.optString("extractor_key").ifBlank { obj.optString("extractor") }
        val durSec = obj.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it }
        val dur = formatDuration(durSec)
        val thumb = obj.optString("thumbnail")
        val fa = obj.optJSONArray("formats") ?: JSONArray()
        val formats = parseFormats(fa)
        // Best audio-only stream, merged into every video-only format at download time.
        var audioSize = 0L
        for (i in 0 until fa.length()) {
            val f = fa.optJSONObject(i) ?: continue
            val v = f.optString("vcodec"); val a = f.optString("acodec")
            if ((v == "none" || v.isBlank()) && a.isNotBlank() && a != "none") audioSize = maxOf(audioSize, formatSize(f, durSec))
        }
        val heights = HashMap<Int, Long>()
        val shorts = HashMap<Int, Int>()
        for (i in 0 until fa.length()) {
            val f = fa.optJSONObject(i) ?: continue
            val h = f.optInt("height", 0)
            val v = f.optString("vcodec"); val a = f.optString("acodec")
            if (h <= 0 || v == "none") continue
            var sz = formatSize(f, durSec)
            val videoOnly = a == "none" || a.isBlank()
            if (sz > 0 && videoOnly) sz += audioSize
            heights[h] = maxOf(heights[h] ?: 0L, sz)
            val w = f.optInt("width", 0)
            if (w > 0) shorts[h] = minOf(w, h)
        }
        return VideoInfo(url, title, site, dur, thumb, formats, durSec,
            heights.entries.sortedByDescending { it.key }.map { it.key to it.value }, audioSize, shorts)
    }

    /** filesize, else filesize_approx, else bitrate x duration. 0 when nothing is known. */
    private fun formatSize(f: JSONObject, durationSec: Double): Long {
        val exact = f.optLong("filesize", 0)
        if (exact > 0) return exact
        val approx = f.optLong("filesize_approx", 0)
        if (approx > 0) return approx
        val tbr = f.optDouble("tbr", 0.0)
        return if (!tbr.isNaN() && tbr > 0 && durationSec > 0) (tbr * 1000.0 / 8.0 * durationSec).toLong() else 0L
    }

    /** Item 220: adds TikTok's original (often 1080p) file as the top quality when it beats the listed ones. */
    private fun withTikTokOriginal(info: VideoInfo, url: String): VideoInfo {
        if (!TikTokFallback.isTikTokUrl(url)) return info
        val orig = try { TikTokOriginal.lookup(url) } catch (_: Throwable) { null }
        return TikTokOriginal.merge(info, orig)
    }

    /** Every video on a profile / playlist / channel page (flat, no download). Max 300. */
    fun listEntries(url: String, referer: String = ""): List<Pair<String, String>> {
        if (!await()) throw IllegalStateException(initError ?: "yt-dlp is not ready")
        val req = YoutubeDLRequest(url)
        applyHeaders(req, url, referer, "", "")
        req.addOption("-J")
        req.addOption("--flat-playlist")
        req.addOption("--yes-playlist")
        req.addOption("--playlist-end", "300")
        req.addOption("--no-warnings")
        val out = useLock.read { YoutubeDL.getInstance().execute(req, null, null) }
        val json = out.out ?: "{}"
        val start = json.indexOf('{')
        val obj = JSONObject(if (start >= 0) json.substring(start) else json)
        return entriesFrom(obj, url)
    }

    fun entriesFrom(obj: JSONObject, pageUrl: String): List<Pair<String, String>> {
        val entries = obj.optJSONArray("entries")
        if (entries == null) {
            return if (obj.has("formats") || obj.has("url")) listOf(pageUrl to obj.optString("title")) else emptyList()
        }
        val out = ArrayList<Pair<String, String>>()
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            var u = e.optString("webpage_url").ifBlank { e.optString("url") }
            if (!u.startsWith("http")) {
                val id = e.optString("id").ifBlank { u }
                u = when (e.optString("ie_key").lowercase()) {
                    "youtube" -> "https://www.youtube.com/watch?v=$id"
                    else -> ""
                }
            }
            if (u.startsWith("http")) out.add(u to e.optString("title"))
        }
        return out.distinctBy { it.first }
    }

    private fun parseFormats(arr: JSONArray): List<VideoFormat> {
        val out = ArrayList<VideoFormat>()
        var bestAv = ""
        var bestH = -1
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val id = f.optString("format_id")
            if (id.isBlank()) continue
            val vcodec = f.optString("vcodec")
            val acodec = f.optString("acodec")
            val ext = f.optString("ext").ifBlank { "mp4" }
            val h = f.optInt("height", 0)
            val size = f.optLong("filesize", 0).let { if (it > 0) it else f.optLong("filesize_approx", 0) }
            val note = f.optString("format_note").ifBlank { if (h > 0) "${h}p" else ext }
            val isAudio = (vcodec == "none" || vcodec.isBlank()) && acodec != "none"
            val hasBoth = vcodec != "none" && vcodec.isNotBlank() && acodec != "none" && acodec.isNotBlank()
            if (hasBoth && h >= bestH) { bestH = h; bestAv = id }
            val label = when {
                isAudio -> "Audio only (${ext.uppercase()})"
                h > 0 -> "${h}p"
                else -> note.ifBlank { id }
            }
            out.add(VideoFormat(if (isAudio) "audio:$id" else id, label, note, size, ext, isAudio))
        }
        // Prefer a merged "best" option at the top.
        val best = VideoFormat("best", "Best available", if (bestH > 0) "${bestH}p" else "best", 0, "mp4", false)
        val unique = out.distinctBy { it.label + it.ext + it.isAudio }
            .sortedWith(compareBy<VideoFormat> { it.isAudio }.thenByDescending { it.label.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 })
        val mp3 = VideoFormat("audio:best", "Audio only (MP3)", "mp3", 0, "mp3", true)
        return listOf(best) + unique.filter { !it.isAudio }.take(10) + mp3 + unique.filter { it.isAudio }.take(3)
    }

    /**
     * Bug 152: copies a raw MPEG-TS file into a real MP4 with the bundled ffmpeg (no re-encode),
     * the same step yt-dlp's FixupM3u8 runs. Uses the binary and library path that
     * youtubedl-android sets up for yt-dlp. Returns false on any failure.
     */
    fun remuxToMp4(src: File, dst: File): Boolean = remuxToMp4(src, dst, null)

    /** Item 180: [progressFile], when given, gets ffmpeg's `-progress` output while it remuxes. */
    fun remuxToMp4(src: File, dst: File, progressFile: File?): Boolean {
        if (!await()) return false
        val app = com.shekh.bddm.BDDMApp.instance
        val bin = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!bin.exists()) return false
        val packages = File(File(app.noBackupFilesDir, "youtubedl-android"), "packages")
        val libs = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(File(packages, it), "usr/lib").absolutePath }
        return try {
            useLock.read {
                val args = VideoFinalizer.remuxArgsFor(src, dst)
                val pb = ProcessBuilder(listOf(bin.absolutePath) +
                    if (progressFile != null) MergeProgress.withProgress(args, progressFile) else args).redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = libs
                pb.environment()["TMPDIR"] = app.cacheDir.absolutePath
                val p = pb.start()
                p.inputStream.bufferedReader().use { it.readText() }
                if (!p.waitFor(30, TimeUnit.MINUTES)) { p.destroy(); false } else p.exitValue() == 0
            }
        } catch (_: Throwable) { false }
    }

    /**
     * Item 180: the bundled ffmpeg's own report about [f] ("ffmpeg -i f"), which holds its
     * "Duration:" line. Reading the header only; it does not decode the video.
     */
    fun ffmpegInfo(f: File): String {
        if (!await()) return ""
        val app = com.shekh.bddm.BDDMApp.instance
        val bin = File(app.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        if (!bin.exists() || !f.isFile) return ""
        val packages = File(File(app.noBackupFilesDir, "youtubedl-android"), "packages")
        val libs = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(File(packages, it), "usr/lib").absolutePath }
        return try {
            val pb = ProcessBuilder(bin.absolutePath, "-hide_banner", "-nostdin", "-i", f.absolutePath).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libs
            pb.environment()["TMPDIR"] = app.cacheDir.absolutePath
            val p = pb.start()
            val text = p.inputStream.bufferedReader().use { it.readText() }
            if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroy(); "" } else text
        } catch (_: Throwable) { "" }
    }

    /** Item 180: where ffmpeg writes its progress for [processId]'s job. */
    fun mergeProgressFile(processId: String): File {
        val dir = File(com.shekh.bddm.BDDMApp.instance.cacheDir, "bddm-merge").apply { mkdirs() }
        return File(dir, processId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".progress")
    }

    fun cancel(processId: String) {
        try { YoutubeDL.getInstance().destroyProcessById(processId) } catch (_: Throwable) {}
    }

    fun download(
        url: String,
        formatId: String,
        dir: File,
        processId: String? = null,
        referer: String = "",
        userAgent: String = "",
        cookie: String = "",
        title: String = "",
        limitBps: Long = 0,
        outputName: String = "",
        mergeProgressFile: File? = null, // item 180: ffmpeg writes its merge progress here
        onProgress: (percent: Float, eta: Long, line: String) -> Unit,
    ): File {
        if (!await()) throw IllegalStateException(initError ?: "yt-dlp is not ready")
        dir.mkdirs()
        // Item 40 + 127: readable name, unique if several downloads share a title.
        val extHint = if (formatId.startsWith("audio:") || formatId == "bestaudio") "mp3" else "mp4"
        val allocated = if (outputName.isNotBlank()) File(outputName).name
            else UniqueFileNames.allocate(dir, UniqueFileNames.suggested(title, url, ext = extHint))
        val stem = allocated.substringBeforeLast('.')
        val tmpl = File(dir, "$stem.%(ext)s").absolutePath
        val cookieHdr = cookie.ifBlank { BrowserAuth.cookieHeader(url, referer) }
        val ua = userAgent.ifBlank { BrowserAuth.browserUserAgent() }
        val jar = try {
            BrowserAuth.writeCookiesFile(listOf(url, referer).filter { it.startsWith("http") }, File(dir, ".bddm-cookies-${processId ?: "dl"}.txt"))
        } catch (_: Exception) { null }
        try {
        val req = YoutubeDLRequest(url)
        applyHeaders(req, url, referer, ua, cookieHdr, jar)
        req.addOption("-o", tmpl)
        req.addOption("--no-playlist")
        req.addOption("--no-mtime")
        req.addOption("--newline")
        req.addOption("--retries", "5")
        req.addOption("--fragment-retries", "10")
        // Item 137: HLS/DASH parts are fetched in parallel (yt-dlp ignores this for single files).
        req.addOption("--concurrent-fragments", CONCURRENT_FRAGMENTS.toString())
        if (limitBps > 0) req.addOption("--limit-rate", "${limitBps / 1024}K")
        if (formatId.startsWith("audio:") || formatId == "bestaudio") {
            // Item 51: audio only, converted to MP3.
            val aid = formatId.removePrefix("audio:")
            req.addOption("-f", if (aid == "best" || aid == "bestaudio" || aid.isBlank()) "ba/b" else "$aid/ba/b")
            req.addOption("-x")
            req.addOption("--audio-format", "mp3")
        } else {
            req.addOption("--merge-output-format", "mp4")
            // Bug 156: keep video/audio parts if the merge fails so Retry can finish without downloading again.
            // Successful runs delete them in DownloadService via YtDlpErrors.cleanupLeftovers.
            req.addOption("--keep-video")
            // Bug 156: without --verbose, yt-dlp's stderr is only the last ERROR line.
            // ffmpeg's command and its own stderr are printed only with --verbose (confirmed
            // on a forced merge failure). Cheap: no extra network, just more log lines.
            req.addOption("--verbose")
            // Item 180: ffmpeg reports how far it is while joining/remuxing, into a file we read.
            if (mergeProgressFile != null) {
                mergeProgressFile.delete()
                val a = MergeProgress.ytDlpArgs(mergeProgressFile)
                if (a.size == 2) req.addOption(a[0], a[1])
            }
            req.addOption("-f", EarlyDownload.selector(formatId))
            EarlyDownload.sortOrder(formatId)?.let { req.addOption("-S", it) }
        }
        var lastFile: File? = null
        val started = System.currentTimeMillis()
        // youtubedl-android delivers stdout lines to this callback; stderr is only in the exception.
        val stdoutLines = ArrayDeque<String>()
        fun keepStdout(line: String) {
            if (line.isBlank()) return
            if (stdoutLines.size >= YtDlpErrors.DETAIL_LINES) stdoutLines.removeFirst()
            stdoutLines.addLast(line)
        }
        val target = File(dir, allocated)
        // Item 220: a TikTok quality that names the original (1080p) file, or "best", downloads that file directly.
        if (TikTokFallback.isTikTokUrl(url) && !formatId.startsWith("audio:") && formatId != "bestaudio") {
            val orig = try { TikTokOriginal.lookup(url) } catch (_: Throwable) { null }
            if (orig != null) {
                val known = probeCache.get(url)
                if (TikTokOriginal.wantsOriginal(formatId, orig, known)) {
                    onProgress(0f, 0L, "[BDDM] Downloading original quality ${orig.width}x${orig.height}")
                    val saved = TikTokOriginal.download(orig, target, onProgress)
                    if (saved != null) return saved
                    keepStdout("[BDDM] Original quality download failed; using the normal quality")
                }
            }
        }
        // Bug 156: parts kept by an earlier failed merge may start with a fake picture; clean them
        // first so a Retry merges them without downloading again. Parts of normal sites are not touched.
        cleanDisguisedParts(target, onProgress)
        fun runYtDlp(execReq: YoutubeDLRequest = req) {
            useLock.read {
            YoutubeDL.getInstance().execute(execReq, processId) { progress, etaInSeconds, line ->
                if (line != null) {
                    keepStdout(line)
                    val dest = Regex("Destination: (.+)").find(line)?.groupValues?.getOrNull(1)
                    if (dest != null) lastFile = File(dest.trim())
                    Regex("Merging formats into \"(.+)\"").find(line)?.groupValues?.getOrNull(1)?.let { lastFile = File(it.trim()) }
                    Regex("\\[ExtractAudio\\] Destination: (.+)").find(line)?.groupValues?.getOrNull(1)?.let { lastFile = File(it.trim()) }
                    Regex("\\[download\\] (.+) has already been downloaded").find(line)?.groupValues?.getOrNull(1)?.let { lastFile = File(it.trim()) }
                }
                onProgress(progress, etaInSeconds.toLong(), line ?: "")
            }
            }
        }
        fun buildDirectRequest(directUrl: String): YoutubeDLRequest {
            val dr = YoutubeDLRequest(directUrl)
            if (ua.isNotBlank()) dr.addOption("--user-agent", ua)
            dr.addOption("-o", tmpl)
            dr.addOption("--no-playlist")
            dr.addOption("--no-mtime")
            dr.addOption("--newline")
            dr.addOption("--retries", "5")
            if (limitBps > 0) dr.addOption("--limit-rate", "${limitBps / 1024}K")
            if (formatId.startsWith("audio:") || formatId == "bestaudio") {
                dr.addOption("-x")
                dr.addOption("--audio-format", "mp3")
            } else {
                dr.addOption("--merge-output-format", "mp4")
                dr.addOption("--verbose")
            }
            return dr
        }
        try {
            try {
                runYtDlp()
            } catch (first: Throwable) {
                if (first is InterruptedException || first is YoutubeDL.CanceledException) throw first
                // Bug 156: the merge failed because the downloaded parts begin with a fake picture.
                // Remove it from the kept parts and run again: yt-dlp finds them "already downloaded" and
                // only merges (no new download). Done once; any other failure is reported as before.
                if (cleanDisguisedParts(target, onProgress)) {
                    keepStdout("[BDDM] First run failed: " + YtDlpErrors.shortMessage(first.message.orEmpty()))
                    keepStdout("[BDDM] Removed the fake image headers from the downloaded parts; merging again")
                    runYtDlp()
                } else if (TikTokFallback.shouldFallback(url, first.message.orEmpty() + "\n" + stdoutLines.joinToString("\n"))) {
                    // Item 202: TikTok web page blocked by sensitive-content login wall or HTTP 403.
                    keepStdout("[BDDM] TikTok web page blocked; trying TikTok mobile stream fallback")
                    onProgress(0f, 0L, "[BDDM] Trying TikTok mobile stream fallback…")
                    val resolved = try { TikTokFallback.resolve(url) } catch (_: Throwable) { null }
                    val candidates = if (resolved != null) TikTokFallback.pickStreamUrls(resolved, formatId) else emptyList()
                    if (candidates.isEmpty()) throw first
                    var lastErr: Throwable = first
                    var ok = false
                    for (directUrl in candidates) {
                        try {
                            runYtDlp(buildDirectRequest(directUrl))
                            ok = true
                            break
                        } catch (e: Throwable) {
                            if (e is InterruptedException || e is YoutubeDL.CanceledException) throw e
                            lastErr = e
                        }
                    }
                    if (!ok) throw lastErr
                } else {
                    throw first
                }
            }
        } catch (t: Throwable) {
            if (t is InterruptedException || t is YoutubeDL.CanceledException) throw t
            val stdout = stdoutLines.joinToString("\n")
            val stderr = t.message.orEmpty()
            val detail = YtDlpErrors.report(stdout, stderr, dir, allocated)
            throw YtDlpDownloadException(YtDlpErrors.shortMessage(stderr.ifBlank { stdout }), detail)
        }
        if (lastFile != null && lastFile!!.exists()) return lastFile!!
        // pick the newest file in dir as a fallback
        return dir.listFiles()?.filter { it.isFile && it.lastModified() >= started - 2000 }?.maxByOrNull { it.lastModified() }
            ?: throw IllegalStateException("the video was downloaded but the file could not be found")
        } finally {
            UniqueFileNames.release(dir, allocated)
            try { jar?.delete() } catch (_: Exception) {}
        }
    }

    /** Bug 156: removes fake pictures from the parts kept for [target]. True if any part was changed. */
    private fun cleanDisguisedParts(target: File, onProgress: (Float, Long, String) -> Unit): Boolean {
        val changed = try { HiddenMedia.cleanKeptParts(target) } catch (_: Throwable) { 0 }
        if (changed > 0) onProgress(100f, 0, "[BDDM] Cleaning $changed downloaded part(s)")
        return changed > 0
    }

    fun safeFileName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(90).trimEnd('.', ' ')

    private fun formatDuration(s: Double): String {
        if (s <= 0) return ""
        val t = s.toInt()
        val m = t / 60
        val sec = t % 60
        return "%d:%02d".format(m, sec)
    }
}
