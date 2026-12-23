package com.shekh.bddm.data

/**
 * Item 208: Telegram Web plays videos from virtual addresses such as
 * https://web.telegram.org/k/stream/%7B%22dcId%22...%7D. Only Telegram Web's own Service Worker
 * serves them (over MTProto); the server itself answers HTTP 302. So these downloads are read by
 * the Telegram Web page in the in-app browser, and this object holds the pure rules: which links
 * are Telegram streams, the file name / size / type stored in the link, and how each Range answer
 * is checked and placed in the file. Mirrors the PC code (extension/telegram_stream.js, item 204).
 * No Android classes, so it is unit-tested on the JVM.
 */
object TelegramStream {
    const val FORMAT = "telegram"
    const val NO_TAB_MESSAGE = "This Telegram Web video can only be downloaded from the Telegram Web tab. Open the video in Telegram Web in BDDM's browser and download it from there."
    const val TAB_GONE_MESSAGE = "The Telegram Web tab was closed or left the page. Open the video in Telegram Web again and tap Resume."
    const val REDIRECT_MESSAGE = "Telegram Web did not serve this video (HTTP 302). Reload the Telegram Web tab, open the video and tap Resume."
    const val STALLED_MESSAGE = "The Telegram Web tab stopped sending the video. Keep the Telegram Web tab open and tap Resume."

    private val HOSTS = setOf("web.telegram.org", "webk.telegram.org", "weba.telegram.org", "webz.telegram.org")

    private val MIME_EXT = mapOf(
        "video/mp4" to ".mp4", "video/webm" to ".webm", "video/quicktime" to ".mov",
        "video/x-matroska" to ".mkv", "video/x-msvideo" to ".avi", "video/3gpp" to ".3gp", "video/ogg" to ".ogv",
        "audio/mpeg" to ".mp3", "audio/mp4" to ".m4a", "audio/x-m4a" to ".m4a", "audio/ogg" to ".ogg",
        "audio/wav" to ".wav", "audio/flac" to ".flac",
    )
    private val KNOWN_EXTS = setOf(
        ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".3gp", ".ogv", ".mp3", ".m4a", ".ogg", ".wav", ".flac", ".ts",
    )

    data class Parts(val host: String, val pathname: String, val query: String)

    data class Meta(
        val url: String,
        val variant: String,
        val fileName: String,
        val rawFileName: String,
        val size: Long,
        val mimeType: String,
        val docId: String,
    )

    fun splitHttpUrl(raw: String?): Parts? {
        val s = raw?.trim().orEmpty()
        val rest = when {
            s.startsWith("https://", true) -> s.substring(8)
            s.startsWith("http://", true) -> s.substring(7)
            else -> return null
        }
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val host = rest.substring(0, slash).substringBefore(':').lowercase()
        val after = rest.substring(slash)
        val q = after.indexOf('?')
        val h = after.indexOf('#')
        var end = after.length
        if (q in 0 until end) end = q
        if (h in 0 until end) end = h
        val path = after.substring(0, end)
        var query = ""
        if (q >= 0 && (h < 0 || q < h)) query = after.substring(q + 1, if (h >= 0) h else after.length)
        return Parts(host, path, query)
    }

    fun isTelegramHost(host: String?): Boolean = host.orEmpty().lowercase().substringBefore(':') in HOSTS

    /** True for a Telegram Web virtual stream link (served only by Telegram's Service Worker). */
    fun isStreamUrl(url: String?): Boolean {
        val p = splitHttpUrl(url) ?: return false
        if (p.host !in HOSTS) return false
        val path = p.pathname.lowercase()
        return path.startsWith("/k/stream/") || path.startsWith("/stream/") ||
            path.startsWith("/a/progressive/") || path.startsWith("/z/progressive/") ||
            path.startsWith("/progressive/")
    }

    /** Host of any http(s) link, lower case, or "". */
    fun hostOf(url: String?): String = splitHttpUrl(url)?.host ?: ""

    fun mimeToExt(mime: String?): String {
        val ct = mime.orEmpty().lowercase().substringBefore(';').trim()
        MIME_EXT[ct]?.let { return it }
        return if (ct.startsWith("audio/")) ".m4a" else ".mp4"
    }

    fun sanitizeFileName(raw: String?, mime: String?): String {
        val ext = mimeToExt(mime)
        var name = raw.orEmpty()
            .replace(Regex("[\\x00-\\x1f\\x7f]"), " ")
            .replace(Regex("[<>:\"/\\\\|?*]+"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.', ' ')
        if (name.isEmpty()) return "telegram_video$ext"
        if (name.length > 150) name = name.take(150).trim()
        val dot = name.lastIndexOf('.')
        if (dot > 0 && name.substring(dot).lowercase() in KNOWN_EXTS) return name
        return name + ext
    }

    private fun percentDecode(s: String): String? = try {
        // URLDecoder turns '+' into a space; a path keeps '+'.
        java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) { null }

    private fun jsonString(o: org.json.JSONObject, k: String): String =
        if (o.has(k) && !o.isNull(k) && o.opt(k) is String) o.optString(k) else ""

    /** Reads file name, size, type and document id from a Telegram Web stream link. Null if not one. */
    fun parse(url: String?): Meta? {
        if (!isStreamUrl(url)) return null
        val parts = splitHttpUrl(url) ?: return null
        val pathname = parts.pathname
        val low = pathname.lowercase()
        var variant = "webk"
        var rawName = ""
        var size = 0L
        var mime = ""
        var docId = ""
        val streamIdx = low.indexOf("/stream/")
        val progIdx = low.indexOf("/progressive/")
        if (streamIdx >= 0) {
            val payload = pathname.substring(streamIdx + "/stream/".length)
            val candidates = ArrayList<String>()
            candidates.add(payload)
            percentDecode(payload)?.let { if (it != payload) candidates.add(it) }
            var parsed: org.json.JSONObject? = null
            for (c in candidates) {
                val o = try { org.json.JSONObject(c) } catch (_: Exception) { null }
                if (o != null) { parsed = o; break }
            }
            if (parsed != null) {
                rawName = jsonString(parsed, "fileName")
                val sz = parsed.opt("size")?.toString()?.toDoubleOrNull() ?: 0.0
                size = if (sz.isFinite() && sz > 0) sz.toLong() else 0L
                mime = jsonString(parsed, "mimeType")
                val loc = parsed.optJSONObject("location")
                if (loc != null && loc.has("id") && !loc.isNull("id")) docId = loc.opt("id").toString()
            } else {
                val src = candidates.last()
                Regex(""""fileName"\s*:\s*"([^"\\]*(?:\\.[^"\\]*)*)"""").find(src)?.let { rawName = unescapeJson(it.groupValues[1]) }
                    ?: Regex(""""fileName"\s*:\s*"([^"]*)$""").find(src)?.let { rawName = it.groupValues[1] }
                Regex(""""size"\s*:\s*(\d+)""").find(src)?.let { size = it.groupValues[1].toLongOrNull() ?: 0L }
                Regex(""""mimeType"\s*:\s*"([^"]+)"""").find(src)?.let { mime = it.groupValues[1] }
                Regex(""""id"\s*:\s*"?(\d+)"?""").find(src)?.let { docId = it.groupValues[1] }
            }
        } else if (progIdx >= 0) {
            variant = "weba"
            var seg = pathname.substring(progIdx + "/progressive/".length).trim('/')
            seg = percentDecode(seg) ?: seg
            docId = seg
            if (parts.query.isNotEmpty()) {
                for (pair in parts.query.split('&')) {
                    val k = pair.substringBefore('=')
                    val v = percentDecode(pair.substringAfter('=', "")) ?: ""
                    when (k) {
                        "fileName" -> rawName = v.replace('+', ' ')
                        "mimeType" -> mime = v
                        "size" -> size = v.toLongOrNull() ?: 0L
                    }
                }
            }
        }
        if (mime.isBlank()) mime = "video/mp4"
        val base = rawName.trim().ifBlank { if (docId.isNotBlank()) "telegram_$docId" else "telegram_video" }
        return Meta(url!!.trim(), variant, sanitizeFileName(base, mime), rawName.trim(), size, mime, docId)
    }

    private fun unescapeJson(s: String): String = try {
        org.json.JSONArray("[$s]").optString(0, s)
    } catch (_: Exception) { s }

    /**
     * The name to save. A name the user typed wins. Otherwise the name stored in the stream link
     * (as on PC). When the link has none, the name the download sheet suggested is kept, including
     * its quality suffix such as "Telegram Web 590p.mp4".
     */
    fun chooseName(meta: Meta?, customName: String, suggested: String): String {
        val ext = mimeToExt(meta?.mimeType)
        if (customName.isNotBlank()) {
            val c = sanitizeFileName(customName, meta?.mimeType)
            return c
        }
        if (meta != null && meta.rawFileName.isNotBlank()) return meta.fileName
        val s = suggested.trim()
        if (s.isNotBlank() && !s.startsWith("http", true) && !s.contains("%7B", true) && !s.contains('{')) {
            return sanitizeFileName(s, meta?.mimeType)
        }
        return meta?.fileName ?: ("telegram_video$ext")
    }

    data class ContentRange(val start: Long, val end: Long, val total: Long)

    /** "bytes 0-524287/151900402", "bytes *&#47;151900402". */
    fun parseContentRange(header: String?): ContentRange? {
        val m = Regex("""^bytes\s+(?:(\d+)-(\d+)|\*)/(\d+|\*)$""", RegexOption.IGNORE_CASE).find(header?.trim().orEmpty()) ?: return null
        return ContentRange(
            m.groupValues[1].toLongOrNull() ?: -1L,
            m.groupValues[2].toLongOrNull() ?: -1L,
            if (m.groupValues[3] != "*") m.groupValues[3].toLongOrNull() ?: 0L else 0L,
        )
    }

    /** What to do with one answer from the page: write [data] (already trimmed) or fail. */
    sealed class Step {
        data class Write(val skip: Int, val keep: Int, val total: Long, val whole: Boolean) : Step()
        data class Fail(val message: String) : Step()
        object End : Step()
    }

    /**
     * Checks a Range answer for the chunk that starts at [offset] and says which part of its
     * [length] bytes belongs at [offset]. [status] 0 means the page reported a redirect.
     */
    fun checkAnswer(status: Int, redirected: Boolean, contentRange: String?, contentType: String?, offset: Long, length: Int, knownTotal: Long): Step {
        if (redirected || status == 0 || status in 300..399) return Step.Fail(REDIRECT_MESSAGE)
        if (status == 416) {
            val cr = parseContentRange(contentRange)
            val total = cr?.total ?: knownTotal
            return if (offset > 0 && total > 0 && offset >= total) Step.End else Step.Fail("Telegram Web refused this part of the video (HTTP 416).")
        }
        if (status != 206 && status != 200) return Step.Fail("Telegram Web returned HTTP $status for this video.")
        val ct = contentType.orEmpty().lowercase()
        if (ct.startsWith("text/html")) return Step.Fail(REDIRECT_MESSAGE)
        var total = knownTotal
        if (status == 206) {
            val cr = parseContentRange(contentRange)
            if (cr != null && cr.total > 0) total = cr.total
            var skip = 0
            if (cr != null && cr.start in 0 until offset) skip = (offset - cr.start).toInt()
            if (cr != null && cr.start > offset) return Step.Fail("Telegram Web sent the wrong part of the video.")
            var keep = (length - skip).coerceAtLeast(0)
            if (total > 0 && offset + keep > total) keep = (total - offset).toInt().coerceAtLeast(0)
            return Step.Write(skip, keep, total, false)
        }
        // 200: the whole file came at once (Range ignored).
        if (ct.startsWith("text/")) return Step.Fail(REDIRECT_MESSAGE)
        return Step.Write(0, length, if (total > 0) total else length.toLong(), true)
    }
}
