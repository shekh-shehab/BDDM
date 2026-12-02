package com.shekh.bddm.data

import java.io.File
import java.net.URL

/**
 * Item 129: the exact browser session a page was viewed with — cookies for the
 * page and the media host (including Cloudflare's cf_clearance), the WebView
 * User-Agent, Referer and Origin — so downloads are not blocked as a bare bot.
 */
object BrowserAuth {
    @Volatile var userAgent: String = ""

    /** Optional override for tests (returns the Cookie header for a URL). */
    var cookieReader: (String) -> String? = { url ->
        try { android.webkit.CookieManager.getInstance().getCookie(url) } catch (_: Throwable) { null }
    }

    fun browserUserAgent(): String = userAgent.trim()

    fun originOf(url: String): String = try {
        val u = URL(url)
        if (u.protocol.equals("http", true) || u.protocol.equals("https", true)) {
            u.protocol.lowercase() + "://" + u.authority
        } else ""
    } catch (_: Exception) { "" }

    fun hostOf(url: String): String = try { URL(url).host.orEmpty().lowercase() } catch (_: Exception) { "" }

    fun mergeCookieHeaders(vararg headers: String?): String {
        val map = LinkedHashMap<String, String>()
        for (h in headers) {
            if (h.isNullOrBlank()) continue
            for (part in h.split(';')) {
                val kv = part.trim()
                if (kv.isBlank() || !kv.contains('=')) continue
                val name = kv.substringBefore('=').trim()
                val value = kv.substringAfter('=').trim()
                if (name.isNotBlank()) map[name] = value
            }
        }
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** Cookie header that includes cookies for the media URL and the page that opened it. */
    fun cookieHeader(mediaUrl: String, pageUrl: String = ""): String {
        val urls = linkedSetOf<String>()
        if (mediaUrl.startsWith("http")) urls.add(mediaUrl)
        if (pageUrl.startsWith("http")) {
            urls.add(pageUrl)
            originOf(pageUrl).takeIf { it.startsWith("http") }?.let { urls.add("$it/") }
        }
        originOf(mediaUrl).takeIf { it.startsWith("http") }?.let { urls.add("$it/") }
        return mergeCookieHeaders(*urls.map { cookieReader(it) }.toTypedArray())
    }

    fun netscapeLines(host: String, cookieHeader: String): List<String> {
        if (host.isBlank() || cookieHeader.isBlank()) return emptyList()
        val domains = domainForms(host)
        val out = ArrayList<String>()
        for (part in cookieHeader.split(';')) {
            val kv = part.trim()
            if (!kv.contains('=')) continue
            val name = kv.substringBefore('=').trim()
            val value = kv.substringAfter('=').trim()
            if (name.isBlank()) continue
            for (d in domains) {
                val flag = if (d.startsWith(".")) "TRUE" else "FALSE"
                out.add(listOf(d, flag, "/", "TRUE", "2147483647", name, value).joinToString("\t"))
            }
        }
        return out
    }

    fun domainForms(host: String): List<String> {
        val h = host.trim().lowercase().removePrefix(".")
        if (h.isBlank()) return emptyList()
        val out = linkedSetOf(h)
        val parts = h.split('.')
        if (parts.size >= 3) out.add("." + parts.drop(1).joinToString("."))
        else if (parts.size == 2) out.add(".$h")
        return out.toList()
    }

    /** Writes a Netscape cookie file covering every host in [urls]. Returns null if nothing to write. */
    fun writeCookiesFile(urls: Collection<String>, dest: File): File? {
        val lines = ArrayList<String>()
        lines.add("# Netscape HTTP Cookie File")
        val seen = HashSet<String>()
        for (u in urls) {
            if (!u.startsWith("http")) continue
            val host = hostOf(u)
            val header = cookieReader(u) ?: continue
            for (line in netscapeLines(host, header)) {
                if (seen.add(line)) lines.add(line)
            }
        }
        if (lines.size <= 1) return null
        dest.parentFile?.mkdirs()
        dest.writeText(lines.joinToString("\n") + "\n")
        return dest
    }

    fun headers(mediaUrl: String, pageUrl: String, userAgent: String = browserUserAgent()): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val ua = userAgent.ifBlank { browserUserAgent() }
        if (ua.isNotBlank()) out["User-Agent"] = ua
        val referer = pageUrl.takeIf { it.startsWith("http") } ?: ""
        if (referer.isNotBlank()) out["Referer"] = referer
        val origin = originOf(referer.ifBlank { mediaUrl })
        if (origin.isNotBlank()) out["Origin"] = origin
        val cookie = cookieHeader(mediaUrl, pageUrl)
        if (cookie.isNotBlank()) out["Cookie"] = cookie
        return out
    }

    fun complete(mediaUrl: String, pageUrl: String, existing: Map<String, String>): Map<String, String> {
        val fresh = headers(mediaUrl, pageUrl, existing["User-Agent"] ?: browserUserAgent())
        val out = HashMap(fresh)
        existing.forEach { (k, v) -> if (v.isNotBlank()) out[k] = v }
        if (out["Cookie"].isNullOrBlank()) cookieHeader(mediaUrl, pageUrl).takeIf { it.isNotBlank() }?.let { out["Cookie"] = it }
        return out
    }

    /** True when a title is a random player id or a base64-looking blob, not a readable name. */
    fun looksLikeCodeTitle(s: String): Boolean {
        val t = s.trim().substringBefore('?').substringAfterLast('/')
        if (t.length < 10) return false
        if (t.any { it.isWhitespace() }) return false
        if (t.startsWith("http://") || t.startsWith("https://")) return true
        val body = t.substringBeforeLast('.')
        val alnum = body.count { it.isLetterOrDigit() }
        return body.length >= 10 && alnum >= body.length * 9 / 10 && body.any { it.isDigit() } && body.any { it.isLetter() }
    }

    private val streamExt = setOf("m3u8", "m3u", "mpd", "ts", "m4s", "f4m", "ism")
    private val mediaExt = setOf("mp4", "webm", "mkv", "m4v", "mov", "m4a", "mp3", "aac")
    private val genericStems = setOf(
        "master", "index", "playlist", "manifest", "video", "chunklist", "prog_index", "media",
        "stream", "main", "mono", "output", "source", "videoplayback", "hls", "dash",
    )

    /** Item 133: "master.m3u8", "index.m3u8", "video.mp4" say nothing about the video. */
    fun isGenericStreamName(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || t.any { it.isWhitespace() }) return false
        val name = t.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        val stem = name.substringBeforeLast('.').lowercase()
        if (ext in streamExt) return true
        val baseStem = stem.trimEnd { it.isDigit() || it == '_' || it == '-' }
        return (ext in mediaExt || ext.isEmpty()) && (stem in genericStems || baseStem in genericStems)
    }

    private val playerBrandNames = setOf(
        "megaplay", "megacloud", "vidstream", "vidcloud", "mycloud", "rapidcloud", "filemoon",
        "streamtape", "mixdrop", "videojs", "jwplayer", "player", "video", "index", "embed",
        "stream", "media", "watch", "file", "playlist", "manifest",
    )

    /**
     * Item 155: a title that is only a player/iframe name, not the show or file —
     * "File 185430 - MegaPlay", "MegaPlay", "Video", "index", a hash or a number.
     */
    fun isGenericPlayerTitle(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return true
        if (looksLikeCodeTitle(t) || isGenericStreamName(t)) return true
        val folded = t.lowercase().replace(Regex("\\s+"), " ").trim()
        val bare = folded.replace(Regex("[._\\-\\s]"), "")
        if (folded in playerBrandNames || bare in playerBrandNames) return true
        if (Regex("""^file\s*[-#:]?\s*\d+(\s*[-–—|:]\s*.+)?$""", RegexOption.IGNORE_CASE).matches(t)) return true
        if (Regex("""^(video|player|stream|embed|watch|file|media|index)\s*[-#:]?\s*\d*$""", RegexOption.IGNORE_CASE).matches(t)) return true
        if (Regex("""^.+\s*[-–—|:]\s*file\s*[-#:]?\s*\d+$""", RegexOption.IGNORE_CASE).matches(t)) return true
        val stem = t.substringBefore('?').substringBefore('#').substringAfterLast('/').substringBeforeLast('.')
        if (stem.matches(Regex("""\d+"""))) return true
        if (stem.length >= 8 && stem.all { it.isLetterOrDigit() } && stem.any { it.isDigit() } &&
            stem.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return true
        return false
    }

    private val siteLabelSkip = setOf(
        "www", "com", "net", "org", "io", "co", "uk", "tv", "app", "dev", "site", "info", "xyz",
        "cc", "me", "us", "biz", "online", "watch", "vercel", "github", "netlify", "pages", "wix",
    )
    /** Host labels worth stripping from the end of a page title (" - Anikoto"). */
    fun siteNamesFrom(pageUrl: String): List<String> {
        val host = hostOf(pageUrl).removePrefix("www.")
        if (host.isBlank()) return emptyList()
        val parts = host.split('.')
        val out = LinkedHashSet<String>()
        out.add(host)
        if (parts.size >= 2) out.add(parts.dropLast(1).joinToString("."))
        parts.filter { it.length >= 3 && it !in siteLabelSkip }.forEach { out.add(it) }
        return out.toList()
    }

    /**
     * Item 155: drop watch-page fluff and the site's own name so a tab title like
     * "Watch Free! Fool Night Episode 1 Online in HD - Anikoto" becomes "Fool Night - Episode 1".
     * Already-clean titles are left alone.
     */
    fun cleanPageTitle(pageTitle: String, pageUrl: String = ""): String {
        var t = pageTitle.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return t
        val original = t
        var i = 0
        while (i++ < 8) {
            val before = t
            t = t.replace(Regex("^(watch\\s+free!?|watch\\s+online:?|streaming:?)\\s+", RegexOption.IGNORE_CASE), "")
            t = t.replace(Regex(
                "\\s*[-|–—•]?\\s*(online(\\s+in)?(\\s+hd)?|watch(\\s+online)?|free(\\s+online)?|for\\s+free)\\s*$",
                RegexOption.IGNORE_CASE,
            ), "")
            for (name in siteNamesFrom(pageUrl)) {
                t = t.replace(Regex("\\s*[-|–—•]\\s*" + Regex.escape(name) + "\\s*$", RegexOption.IGNORE_CASE), "")
            }
            t = t.trim(' ', '-', '|', '–', '—', '•', ':', '!', '.')
            if (t == before) break
        }
        if (t.isEmpty()) return original
        if (t != original) {
            val ep = Regex("""^(.+\S)\s+(episode|ep\.?)\s*(\d+)\s*$""", RegexOption.IGNORE_CASE).matchEntire(t)
            if (ep != null && !ep.groupValues[1].endsWith("-")) {
                t = ep.groupValues[1].trim() + " - Episode " + ep.groupValues[3]
            }
        }
        return t
    }

    private val episodeMarker = Regex(
        """(?i)(\bepisode\b|\bep\.?\s*\d|\bseason\b|\bs\d{1,2}\s*e\d{1,3}\b|\bpart\s*\d|\bchapter\s*\d)""",
    )
    fun hasEpisodeMarker(t: String): Boolean = episodeMarker.containsMatchIn(t)

    /** "/watch/fool-night-faef2/ep-1" -> 1, "/episode-12-title" -> 12; null when the link has no episode. */
    fun episodeFromUrl(pageUrl: String): Int? {
        val path = pageUrl.substringBefore('?').substringBefore('#').substringAfter("://", pageUrl).substringAfter('/', "")
        for (seg in path.split('/').filter { it.isNotEmpty() }.asReversed()) {
            val m = Regex("""(?i)^(?:ep|episode)[-_]?(\d{1,4})(?:[-_].*)?$""").matchEntire(seg) ?: continue
            return m.groupValues[1].toIntOrNull()
        }
        return null
    }

    private fun foldTitle(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Item 157: a player frame can name only the show ("Fool Night") while the tab title or link says which
     * episode it is. When the chosen name is the start of the cleaned tab title, use the longer tab title; when
     * the tab title has no episode either but the link does (/ep-1), add " - Episode N".
     */
    fun completeWithPage(chosen: String, pageTitle: String, pageUrl: String): String {
        val c = chosen.trim()
        if (c.isEmpty() || hasEpisodeMarker(c)) return c
        val page = cleanPageTitle(pageTitle, pageUrl)
        val nc = foldTitle(c)
        if (page.isBlank() || nc.isEmpty() || isGenericPlayerTitle(page)) return c
        val np = foldTitle(page)
        if (!np.startsWith(nc)) return c
        if (np.length > nc.length && hasEpisodeMarker(page)) return page
        if (!hasEpisodeMarker(page)) {
            val ep = episodeFromUrl(pageUrl) ?: return c
            return "$c - Episode $ep"
        }
        return c
    }

    fun readableTitle(title: String, pageTitle: String, url: String = "", pageUrl: String = ""): String {
        val t = title.trim()
        val cleanedT = cleanPageTitle(t, pageUrl)
        val page = cleanPageTitle(pageTitle, pageUrl)
        fun good(x: String) = x.isNotBlank() && !isGenericPlayerTitle(x)
        if (good(t)) return completeWithPage(if (good(cleanedT)) cleanedT else t, pageTitle, pageUrl)
        if (good(page)) return page
        if (good(pageTitle)) return pageTitle.trim()
        val file = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val stem = file.substringBeforeLast('.')
        if (stem.isNotBlank() && !isGenericPlayerTitle(stem) && !isGenericStreamName(file) && stem.lowercase() !in genericStems) return stem
        return listOf(cleanedT, page, t, pageTitle.trim()).firstOrNull { it.isNotBlank() && !isGenericPlayerTitle(it) } ?: "Video"
    }

    fun isPlaylistBody(text: String): Boolean {
        val s = text.trimStart('\uFEFF', ' ', '\t', '\n', '\r')
        return s.startsWith("#EXTM3U") || s.contains("#EXT-X-STREAM-INF") || s.contains("#EXTINF:")
    }

    fun looksBlockedOrExpired(text: String, code: Int = 0): Boolean {
        if (code in setOf(401, 403, 429, 503)) return true
        if (isPlaylistBody(text)) return false
        val l = text.lowercase()
        return l.contains("cloudflare") || l.contains("cf-browser-verification") ||
            l.contains("just a moment") || l.contains("attention required") ||
            l.contains("<html") || l.contains("<!doctype") || text.isBlank()
    }

    fun staleStreamMessage(): String =
        "This video link expired or the site blocked the download. Play the video again in the BDDM browser, then download it."

    /**
     * When the user picked an embed or page URL, use a real m3u8/mp4 captured
     * from that page if we have one (item 131).
     */
    fun preferredStream(items: List<DetectedMedia>, pickedUrl: String): DetectedMedia? {
        val picked = items.find { it.url == pickedUrl }
        val real = items.filter { it.kind == MediaKind.DIRECT || it.kind == MediaKind.AUDIO || it.kind == MediaKind.HLS || it.kind == MediaKind.DASH }
        if (real.isEmpty()) return null
        val alreadyReal = real.find { it.url == pickedUrl }
        if (alreadyReal != null) return alreadyReal
        val samePage = real.filter { m ->
            val page = picked?.pageUrl ?: pickedUrl
            m.pageUrl == page || m.pageUrl == pickedUrl || pickedUrl == m.pageUrl
        }
        return (samePage.ifEmpty { real }).minByOrNull { rank(it.kind) }
    }

    /** Hide embed/page fallbacks when a real stream was captured, and fix unreadable titles. */
    fun preferCapturedStreams(items: List<DetectedMedia>): List<DetectedMedia> {
        val goodTitle = items.map { it.title }.filter { it.isNotBlank() && !isGenericPlayerTitle(it) }.maxByOrNull { it.length }.orEmpty()
        fun named(m: DetectedMedia): DetectedMedia {
            val t = readableTitle(m.title, goodTitle, m.url, m.tabUrl.ifBlank { m.pageUrl })
            return if (t == m.title) m else m.copy(title = t)
        }
        val real = items.filter { it.kind == MediaKind.DIRECT || it.kind == MediaKind.AUDIO || it.kind == MediaKind.HLS || it.kind == MediaKind.DASH }
        if (real.isNotEmpty()) return real.map(::named)
        return items.map(::named)
    }

    private fun rank(k: MediaKind) = when (k) {
        MediaKind.DIRECT -> 0
        MediaKind.HLS, MediaKind.DASH -> 1
        MediaKind.AUDIO -> 2
        else -> 9
    }
}
