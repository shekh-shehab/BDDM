package com.shekh.bddm.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/**
 * Item 202: TikTok's web page gates sensitive/age-restricted videos behind a login wall
 * ("This post may not be comfortable for some audiences. Log in...") and sometimes blocks
 * webpage scraping with HTTP 403. When yt-dlp's web extractor fails on a TikTok video link,
 * this fallback resolves the video through TikTok's mobile feed API (with a secondary public
 * resolver if the feed API rate-limits) and returns direct watermark-free MP4 stream URLs.
 */
object TikTokFallback {

    data class Stream(
        val url: String,
        val fallbackUrls: List<String>,
        val width: Int,
        val height: Int,
        val size: Long,
        val h264: Boolean = true,
    ) {
        val shortSide: Int get() = if (width > 0 && height > 0) minOf(width, height) else maxOf(width, height)
        val allUrls: List<String> get() = (listOf(url) + fallbackUrls).filter { it.startsWith("http") }.distinct()
    }

    data class ResolvedVideo(
        val videoId: String,
        val title: String,
        val author: String,
        val durationSec: Double,
        val thumbnail: String,
        val streams: List<Stream>,
        val audioUrl: String? = null,
    )

    private val MOBILE_UA =
        "com.zhiliaoapp.musically/2023501030 (Linux; U; Android 14; en_US; Pixel 8; Build/UQ1A.240205.002; Cronet/58.0.2991.0)"
    private val WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36"

    private val API_HOSTS = listOf(
        "api22-normal-c-alisg.tiktokv.com",
        "api16-normal-c-useast1a.tiktokv.com",
        "api16-normal-c-alisg.tiktokv.com",
        "api22-normal-c-useast1a.tiktokv.com",
        "api19-normal-c-useast1a.tiktokv.com",
    )

    private val VIDEO_ID_PATTERNS = listOf(
        Regex("/video/(\\d{8,25})"),
        Regex("/v/(\\d{8,25})"),
        Regex("/embed/v2/(\\d{8,25})"),
        Regex("/player/v1/(\\d{8,25})"),
        Regex("[?&]item_id=(\\d{8,25})"),
    )

    fun isTikTokUrl(url: String): Boolean {
        val host = hostOf(url) ?: return false
        return host == "tiktok.com" || host.endsWith(".tiktok.com")
    }

    private fun hostOf(url: String): String? = try {
        URI(url.trim()).host?.lowercase()?.trimEnd('.')
    } catch (_: Throwable) {
        null
    }

    /** Extracts the numeric TikTok video ID from a canonical TikTok URL, or null for short links. */
    fun extractVideoId(url: String): String? {
        for (p in VIDEO_ID_PATTERNS) {
            val id = p.find(url)?.groupValues?.getOrNull(1)
            if (!id.isNullOrBlank()) return id
        }
        return null
    }

    /** True when yt-dlp failed on a TikTok link and the mobile fallback should be attempted. */
    fun shouldFallback(url: String, errorText: String): Boolean {
        if (!isTikTokUrl(url)) return false
        val low = errorText.lowercase()
        // Don't retry on local/disk/cancellation errors.
        if (low.contains("cancelled") || low.contains("canceled") || low.contains("no space left")) return false
        return true
    }

    /** Follows up to 5 HTTP redirects on short TikTok links (vt.tiktok.com, vm.tiktok.com, /t/...) to find the video ID. */
    fun resolveVideoId(url: String): String? {
        extractVideoId(url)?.let { return it }
        var cur = url.trim()
        for (hop in 0 until 5) {
            val conn = try {
                (URL(cur).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", WEB_UA)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                }
            } catch (_: Throwable) {
                return null
            }
            try {
                val code = conn.responseCode
                val loc = conn.getHeaderField("Location")
                if (code in 300..399 && !loc.isNullOrBlank()) {
                    cur = try { URL(URL(cur), loc).toString() } catch (_: Throwable) { loc }
                    extractVideoId(cur)?.let { return it }
                } else {
                    return extractVideoId(cur)
                }
            } catch (_: Throwable) {
                return null
            } finally {
                try { conn.disconnect() } catch (_: Throwable) {}
            }
        }
        return extractVideoId(cur)
    }

    /** Resolves a TikTok URL to direct stream URLs via TikTok's mobile feed API, with tikwm.com as backup. */
    fun resolve(url: String): ResolvedVideo? {
        if (!isTikTokUrl(url)) return null
        val videoId = resolveVideoId(url)
        if (!videoId.isNullOrBlank()) {
            for (host in API_HOSTS) {
                val body = fetchMobileFeed(host, videoId) ?: continue
                val parsed = parseAwemeFeed(body, videoId)
                if (parsed != null && parsed.streams.isNotEmpty()) return parsed
            }
        }
        val tikwmBody = fetchTikWm(url)
        if (!tikwmBody.isNullOrBlank()) {
            val parsed = parseTikWm(tikwmBody, videoId.orEmpty())
            if (parsed != null && parsed.streams.isNotEmpty()) return parsed
        }
        return null
    }

    /** Convenience wrapper for YtDlp.probe fallback. */
    fun probe(url: String): VideoInfo? = resolve(url)?.let { toVideoInfo(it, url) }

    private fun fetchMobileFeed(host: String, videoId: String): String? {
        val apiUrl = "https://$host/aweme/v1/feed/" +
            "?aweme_id=$videoId" +
            "&iid=7318518857994389254" +
            "&device_id=7318517321748022790" +
            "&channel=googleplay" +
            "&app_name=musical_ly" +
            "&version_code=350103" +
            "&device_platform=android" +
            "&os_version=14"
        return httpRequest(apiUrl, method = "GET", headers = mapOf("User-Agent" to MOBILE_UA))
    }

    private fun fetchTikWm(videoUrl: String): String? {
        val form = "url=" + URLEncoder.encode(videoUrl, "UTF-8") + "&hd=1"
        return httpRequest(
            "https://www.tikwm.com/api/",
            method = "POST",
            headers = mapOf(
                "User-Agent" to WEB_UA,
                "Content-Type" to "application/x-www-form-urlencoded",
            ),
            body = form.toByteArray(Charsets.UTF_8),
        )
    }

    private fun httpRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: ByteArray? = null,
    ): String? {
        val conn = try {
            (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 12_000
                requestMethod = method
                instanceFollowRedirects = true
                for ((k, v) in headers) setRequestProperty(k, v)
                if (body != null) {
                    doOutput = true
                    setFixedLengthStreamingMode(body.size)
                }
            }
        } catch (_: Throwable) {
            return null
        }
        return try {
            if (body != null) {
                conn.outputStream.use { it.write(body) }
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn.disconnect() } catch (_: Throwable) {}
        }
    }

    /** Parses TikTok's /aweme/v1/feed/ JSON response for [videoId]. Pure and unit-tested. */
    fun parseAwemeFeed(json: String, videoId: String): ResolvedVideo? {
        val root = try { JSONObject(json) } catch (_: Throwable) { return null }
        val list = root.optJSONArray("aweme_list") ?: return null
        var aweme: JSONObject? = null
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("aweme_id") == videoId) {
                aweme = item
                break
            }
        }
        if (aweme == null) return null
        val video = aweme.optJSONObject("video") ?: return null

        val streams = ArrayList<Stream>()
        fun addAddr(obj: JSONObject?, h264: Boolean) {
            if (obj == null) return
            val urls = jsonUrlList(obj.optJSONArray("url_list"))
            if (urls.isEmpty()) return
            val w = obj.optInt("width", 0)
            val h = obj.optInt("height", 0)
            val sz = obj.optLong("data_size", 0L).coerceAtLeast(0L)
            streams.add(Stream(urls.first(), urls.drop(1), w, h, sz, h264))
        }

        // Primary watermark-free H.264 stream first, then generic play_addr, then HEVC, then bit_rate list.
        addAddr(video.optJSONObject("play_addr_h264"), h264 = true)
        addAddr(video.optJSONObject("play_addr"), h264 = true)
        addAddr(video.optJSONObject("play_addr_bytevc1"), h264 = false)
        val bitRates = video.optJSONArray("bit_rate")
        if (bitRates != null) {
            for (i in 0 until bitRates.length()) {
                val br = bitRates.optJSONObject(i) ?: continue
                val isHevc = br.optInt("is_bytevc1", 0) == 1
                addAddr(br.optJSONObject("play_addr"), h264 = !isHevc)
            }
        }
        if (streams.isEmpty()) return null

        val deduped = streams
            .sortedWith(
                compareByDescending<Stream> { it.shortSide }
                    .thenByDescending { it.h264 }
                    .thenByDescending { it.size }
            )
            .distinctBy { "${it.width}x${it.height}:${it.size}:${it.h264}" }

        val authorObj = aweme.optJSONObject("author")
        val author = authorObj?.optString("unique_id").orEmpty().ifBlank { authorObj?.optString("nickname").orEmpty() }
        val desc = aweme.optString("desc").trim()
        val title = desc.ifBlank { if (author.isNotBlank()) "TikTok @$author ($videoId)" else "TikTok video $videoId" }
        val durMs = video.optLong("duration", 0L).coerceAtLeast(0L)
        val thumb = firstUrl(video.optJSONObject("cover")) ?: firstUrl(video.optJSONObject("origin_cover")) ?: ""
        val audioUrl = firstUrl(aweme.optJSONObject("music")?.optJSONObject("play_url"))

        return ResolvedVideo(
            videoId = videoId,
            title = title,
            author = author,
            durationSec = durMs / 1000.0,
            thumbnail = thumb,
            streams = deduped,
            audioUrl = audioUrl,
        )
    }

    /** Parses tikwm.com /api/ JSON response. Pure and unit-tested. */
    fun parseTikWm(json: String, fallbackId: String = ""): ResolvedVideo? {
        val root = try { JSONObject(json) } catch (_: Throwable) { return null }
        if (root.optInt("code", -1) != 0) return null
        val data = root.optJSONObject("data") ?: return null
        val id = data.optString("id").ifBlank { fallbackId }
        val hdUrl = data.optString("hdplay").takeIf { it.startsWith("http") }
        val sdUrl = data.optString("play").takeIf { it.startsWith("http") }
        if (hdUrl == null && sdUrl == null) return null

        val streams = ArrayList<Stream>()
        val hdSize = data.optLong("hd_size", 0L).coerceAtLeast(0L)
        val sdSize = data.optLong("size", 0L).coerceAtLeast(0L)
        if (hdUrl != null) {
            val fallbacks = if (sdUrl != null && sdUrl != hdUrl) listOf(sdUrl) else emptyList()
            streams.add(Stream(hdUrl, fallbacks, width = 0, height = 0, size = if (hdSize > 0) hdSize else sdSize, h264 = true))
        }
        if (sdUrl != null && sdUrl != hdUrl) {
            streams.add(Stream(sdUrl, emptyList(), width = 0, height = 0, size = sdSize, h264 = true))
        }
        val authorObj = data.optJSONObject("author")
        val author = authorObj?.optString("unique_id").orEmpty().ifBlank { authorObj?.optString("nickname").orEmpty() }
        val title = data.optString("title").trim().ifBlank {
            if (author.isNotBlank()) "TikTok @$author ($id)" else if (id.isNotBlank()) "TikTok video $id" else "TikTok video"
        }
        val durSec = data.optDouble("duration", 0.0).let { if (it.isNaN() || it < 0) 0.0 else it }
        val thumb = data.optString("cover").ifBlank { data.optString("origin_cover") }
        val audioUrl = data.optString("music").takeIf { it.startsWith("http") }

        return ResolvedVideo(
            videoId = id,
            title = title,
            author = author,
            durationSec = durSec,
            thumbnail = thumb,
            streams = streams,
            audioUrl = audioUrl,
        )
    }

    /** Builds a [VideoInfo] compatible with AddLinkSheet / LinkPaste quality pickers. */
    fun toVideoInfo(resolved: ResolvedVideo, originalUrl: String): VideoInfo {
        val heights = HashMap<Int, Long>()
        val shortSides = HashMap<Int, Int>()
        val videoFormats = ArrayList<VideoFormat>()
        val seenHeight = HashSet<Int>()

        for (s in resolved.streams) {
            val h = s.height
            if (h > 0) {
                heights[h] = maxOf(heights[h] ?: 0L, s.size)
                if (s.width > 0) shortSides[h] = minOf(s.width, h)
                if (seenHeight.add(h)) {
                    val shownP = if (s.width > 0) minOf(s.width, h) else h
                    videoFormats.add(VideoFormat("h:$h", "${shownP}p", "${shownP}p", s.size, "mp4", false))
                }
            }
        }
        val bestStream = resolved.streams.firstOrNull()
        val bestLabel = bestStream?.shortSide?.takeIf { it > 0 }?.let { "${it}p" } ?: "best"
        val best = VideoFormat("best", "Best available", bestLabel, bestStream?.size ?: 0L, "mp4", false)
        val mp3 = VideoFormat("audio:best", "Audio only (MP3)", "mp3", 0L, "mp3", true)
        val dur = formatDuration(resolved.durationSec)

        return VideoInfo(
            url = originalUrl,
            title = resolved.title,
            site = "TikTok",
            duration = dur,
            thumb = resolved.thumbnail,
            formats = listOf(best) + videoFormats + listOf(mp3),
            durationSec = resolved.durationSec,
            heights = heights.entries.sortedByDescending { it.key }.map { it.key to it.value },
            audioSize = 0L,
            shortSides = shortSides,
        )
    }

    /** Selects ordered candidate direct URLs for [formatId] from [resolved]. Pure and unit-tested. */
    fun pickStreamUrls(resolved: ResolvedVideo, formatId: String): List<String> {
        if (resolved.streams.isEmpty()) return listOfNotNull(resolved.audioUrl)
        val chosen: Stream = when {
            formatId.startsWith("h:") -> {
                val maxH = formatId.removePrefix("h:").toIntOrNull() ?: Int.MAX_VALUE
                resolved.streams.firstOrNull { it.height in 1..maxH } ?: resolved.streams.first()
            }
            formatId.startsWith("res:") -> {
                val maxRes = formatId.removePrefix("res:").toIntOrNull() ?: Int.MAX_VALUE
                resolved.streams.firstOrNull { it.shortSide in 1..maxRes } ?: resolved.streams.first()
            }
            else -> resolved.streams.first()
        }
        val ordered = LinkedHashSet<String>()
        ordered.addAll(chosen.allUrls)
        for (other in resolved.streams) {
            if (other !== chosen) ordered.addAll(other.allUrls)
        }
        return ordered.toList()
    }

    private fun jsonUrlList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val u = arr.optString(i).trim()
            if (u.startsWith("http")) out.add(u)
        }
        return out
    }

    private fun firstUrl(obj: JSONObject?): String? =
        jsonUrlList(obj?.optJSONArray("url_list")).firstOrNull()

    private fun formatDuration(s: Double): String {
        if (s <= 0) return ""
        val t = s.toInt()
        val m = t / 60
        val sec = t % 60
        return "%d:%02d".format(m, sec)
    }
}
