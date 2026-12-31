package com.shekh.bddm.data

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Item 220: TikTok keeps the uploaded ("original") video, often 1080p, but its web page and mobile
 * feed API only list transcoded streams (usually up to 720p). The original file is served from
 * tokcdn.com under a signed link that TikTok's own public endpoints do not hand out, so BDDM asks
 * tiktokio.com (which links the original as "Download without watermark (HD)") for that link, reads the
 * real resolution and size from the file header, and offers it as an extra quality. Every existing
 * format stays available; if this lookup fails nothing changes.
 */
object TikTokOriginal {

    const val ID_PREFIX = "ttorig:"

    data class Original(
        val url: String,
        val width: Int,
        val height: Int,
        val size: Long,
        val hasAudio: Boolean,
    ) {
        val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)
        /** Quality id stored in PendingDownload.qualityId, e.g. "ttorig:1440". */
        val formatId: String get() = ID_PREFIX + height
    }

    private val WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"

    private class Cached(val value: Original?, val at: Long)
    private val cache = HashMap<String, Cached>()
    private const val HIT_TTL_MS = 20 * 60 * 1000L
    private const val MISS_TTL_MS = 3 * 60 * 1000L

    fun isOriginalFormat(formatId: String): Boolean = formatId.startsWith(ID_PREFIX)

    /** Looks up the original file for a TikTok link (cached per link for a while). Null when unavailable. */
    fun lookup(url: String): Original? {
        if (!TikTokFallback.isTikTokUrl(url)) return null
        val key = url.trim()
        synchronized(cache) {
            cache[key]?.let { c ->
                val ttl = if (c.value != null) HIT_TTL_MS else MISS_TTL_MS
                if (System.currentTimeMillis() - c.at < ttl) return c.value
            }
        }
        val found = try { fetch(key) } catch (_: Throwable) { null }
        synchronized(cache) { cache[key] = Cached(found, System.currentTimeMillis()) }
        return found
    }

    private fun fetch(url: String): Original? {
        val payload = JSONObject().put("vid", url).put("prefix", "tiktokio.com").toString()
        val body = httpText(
            "https://tiktokio.com/api-tik/html",
            mapOf(
                "User-Agent" to WEB_UA,
                "Content-Type" to "application/json",
                "Origin" to "https://tiktokio.com",
                "Referer" to "https://tiktokio.com/",
                "Accept" to "*/*",
            ),
            payload.toByteArray(Charsets.UTF_8),
        ) ?: return null
        val link = findHdLink(body) ?: return null
        val head = httpRange(link, 512 * 1024) ?: return null
        val info = parseMp4(head.bytes) ?: return null
        if (info.width <= 0 || info.height <= 0) return null
        // The original normally carries its own audio; without it the file would be silent, so skip it.
        if (!info.hasAudio) return null
        return Original(link, info.width, info.height, head.totalSize, info.hasAudio)
    }

    /**
     * Finds the "Download without watermark (HD)" link in tiktokio.com's /api-tik/html response and
     * returns it as an absolute URL. Pure and unit-tested.
     */
    fun findHdLink(html: String): String? {
        if (html.isBlank()) return null
        val anchor = Regex("<a\\b([^>]*)>(.*?)</a>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in anchor.findAll(html)) {
            val text = m.groupValues[2].replace(Regex("<[^>]+>"), " ").replace("&nbsp;", " ")
            if (!Regex("\\bHD\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) continue
            if (text.contains("MP3", ignoreCase = true)) continue
            val href = Regex("href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(m.groupValues[1])?.groupValues?.getOrNull(1)?.replace("&amp;", "&")?.trim() ?: continue
            if (href.startsWith("/api-tik/download")) return "https://tiktokio.com$href"
            if (href.startsWith("https://") && href.contains("tiktokio.com/api-tik/download")) return href
        }
        return null
    }

    data class Mp4Info(val width: Int, val height: Int, val hasAudio: Boolean)

    /** Reads the video track size and whether an audio track exists from the start of an MP4 (needs the moov box). Pure. */
    fun parseMp4(d: ByteArray): Mp4Info? {
        var moovStart = -1
        var moovEnd = -1
        forEachBox(d, 0, d.size) { type, start, end, _ ->
            if (type == "moov" && moovStart < 0) { moovStart = start; moovEnd = end }
        }
        if (moovStart < 0) return null
        var width = 0
        var height = 0
        var audio = false
        forEachBox(d, moovStart, moovEnd) { type, tStart, tEnd, _ ->
            if (type != "trak") return@forEachBox
            var handler = ""
            var w = 0
            var h = 0
            forEachBox(d, tStart, tEnd) { t2, s2, e2, _ ->
                when (t2) {
                    "tkhd" -> {
                        if (e2 - 8 >= s2 && e2 <= d.size) {
                            w = u32(d, e2 - 8) ushr 16
                            h = u32(d, e2 - 4) ushr 16
                        }
                    }
                    "mdia" -> forEachBox(d, s2, e2) { t3, s3, _, _ ->
                        if (t3 == "hdlr" && s3 + 12 <= d.size) handler = String(d, s3 + 8, 4, Charsets.ISO_8859_1)
                    }
                }
            }
            if (handler == "soun") audio = true
            if (handler == "vide" && w > 0 && h > 0 && w.toLong() * h > width.toLong() * height) {
                width = w
                height = h
            }
        }
        if (width <= 0 || height <= 0) return null
        return Mp4Info(width, height, audio)
    }

    private inline fun forEachBox(d: ByteArray, from: Int, to: Int, action: (String, Int, Int, Int) -> Unit) {
        var i = from
        val limit = minOf(to, d.size)
        while (i + 8 <= limit) {
            var size = u32(d, i).toLong() and 0xFFFFFFFFL
            var header = 8
            val type = String(d, i + 4, 4, Charsets.ISO_8859_1)
            if (size == 1L) {
                if (i + 16 > limit) return
                size = u64(d, i + 8)
                header = 16
            } else if (size == 0L) {
                size = (limit - i).toLong()
            }
            if (size < header) return
            val end = (i + size).coerceAtMost(d.size.toLong()).toInt()
            action(type, i + header, end, header)
            i = (i + size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }

    private fun u32(d: ByteArray, i: Int): Int =
        ((d[i].toInt() and 0xFF) shl 24) or ((d[i + 1].toInt() and 0xFF) shl 16) or
            ((d[i + 2].toInt() and 0xFF) shl 8) or (d[i + 3].toInt() and 0xFF)

    private fun u64(d: ByteArray, i: Int): Long =
        ((u32(d, i).toLong() and 0xFFFFFFFFL) shl 32) or (u32(d, i + 4).toLong() and 0xFFFFFFFFL)

    /** Best shorter side among the qualities already listed (falls back to the height when the width is unknown). */
    fun bestShortSide(info: VideoInfo): Int =
        info.heights.maxOfOrNull { (h, _) -> info.shortSides[h] ?: h } ?: 0

    /**
     * Returns [info] with the original file added as the top quality when it is really better:
     * a higher resolution than every listed quality (or nothing listed at all). Pure and unit-tested.
     */
    fun merge(info: VideoInfo, orig: Original?): VideoInfo {
        if (orig == null || orig.height <= 0 || orig.width <= 0) return info
        val best = bestShortSide(info)
        if (info.heights.isNotEmpty() && orig.shortSide <= best) return info
        if (info.heights.any { it.first == orig.height }) return info
        val heights = (listOf(orig.height to orig.size) + info.heights).sortedByDescending { it.first }
        val shorts = info.shortSides + (orig.height to orig.shortSide)
        val label = "${orig.shortSide}p"
        val formats = listOf(VideoFormat(orig.formatId, label, label, orig.size, "mp4", false)) +
            info.formats.filter { it.id != orig.formatId }
        return info.copy(heights = heights, shortSides = shorts, formats = formats)
    }

    /**
     * True when a download with [formatId] should fetch the original file [orig]. The Add download
     * sheet asks for "h:<height>"; "best" (the early "Download best quality" button) takes the original
     * when it beats the listed qualities. Pure and unit-tested.
     */
    fun wantsOriginal(formatId: String, orig: Original, info: VideoInfo?): Boolean {
        if (formatId.startsWith("audio:") || formatId == "bestaudio") return false
        if (isOriginalFormat(formatId)) return formatId.removePrefix(ID_PREFIX).toIntOrNull() == orig.height
        // The cached probe already lists the original itself, so leave that row out when comparing.
        // A listed row with the same height and at least the same resolution is the original's own quality
        // only if it was added by [merge]; otherwise it is an existing format and stays on the normal path.
        if (info != null && info.heights.any { (h, _) -> h == orig.height } && !addedByMerge(info, orig)) return false
        val others = info?.heights?.filter { it.first != orig.height }.orEmpty()
        val listedBest = others.maxOfOrNull { (h, _) -> info?.shortSides?.get(h) ?: h } ?: 0
        val better = info == null || others.isEmpty() || orig.shortSide > listedBest
        if (!better) return false
        if (formatId.startsWith("h:")) return formatId.removePrefix("h:").toIntOrNull() == orig.height
        if (formatId == "best" || formatId.isBlank()) return true
        if (formatId.startsWith("res:")) {
            val n = formatId.removePrefix("res:").toIntOrNull() ?: return true
            return orig.shortSide <= n
        }
        return false
    }

    /** True when [merge] would put (or put) [orig] into [info] as a new top quality. */
    private fun addedByMerge(info: VideoInfo, orig: Original): Boolean {
        if (info.formats.any { it.id == orig.formatId }) return true
        return false
    }

    /** Downloads [orig] to [target]. Returns the file, or null on failure (the caller then uses the normal path). */
    fun download(orig: Original, target: File, onProgress: (Float, Long, String) -> Unit): File? {
        val part = File(target.parentFile, target.name + ".orig.part")
        val conn = try {
            (URL(orig.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", WEB_UA)
            }
        } catch (_: Throwable) {
            return null
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: orig.size
            var done = 0L
            var lastPct = -1
            val started = System.currentTimeMillis()
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                val secs = ((System.currentTimeMillis() - started) / 1000).coerceAtLeast(1)
                                val speed = done / secs
                                val eta = if (speed > 0) (total - done) / speed else 0
                                onProgress(pct.toFloat(), eta, "[download] $pct% of original quality")
                            }
                        }
                    }
                }
            }
            if (done <= 0 || (total > 0 && done < total)) return null
            val head = ByteArray(12)
            val read = part.inputStream().use { it.read(head) }
            if (read < 8 || String(head, 4, 4, Charsets.ISO_8859_1) != "ftyp") return null
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(100f, 0, "[BDDM] Saved original quality ${orig.width}x${orig.height}")
            return target
        } catch (e: InterruptedException) {
            throw e
        } catch (_: Throwable) {
            return null
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
            if (part.exists()) part.delete()
        }
    }

    private class RangeBody(val bytes: ByteArray, val totalSize: Long)

    private fun httpRange(url: String, maxBytes: Int): RangeBody? {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", WEB_UA)
                setRequestProperty("Range", "bytes=0-${maxBytes - 1}")
            }
        } catch (_: Throwable) {
            return null
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val total = if (code == 206) {
                conn.getHeaderField("Content-Range")?.substringAfterLast('/')?.trim()?.toLongOrNull() ?: 0L
            } else conn.contentLengthLong.coerceAtLeast(0L)
            val out = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(32 * 1024)
                while (out.size() < maxBytes) {
                    val n = input.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            RangeBody(out.toByteArray(), if (total > 0) total else out.size().toLong())
        } catch (_: Throwable) {
            null
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun httpText(url: String, headers: Map<String, String>, body: ByteArray): String? {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 12_000
                requestMethod = "POST"
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                for ((k, v) in headers) setRequestProperty(k, v)
            }
        } catch (_: Throwable) {
            return null
        }
        return try {
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }
}
