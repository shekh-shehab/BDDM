package com.shekh.bddm.data

/**
 * Item 121: when an external browser shares a link or hands a download to BDDM,
 * decide what to confirm and whether the in-app browser should stay out of it.
 */
object HandoffPolicy {
    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_DOWNLOAD = "android.intent.action.DOWNLOAD"

    private val BROWSE_MIME = setOf(
        "text/html",
        "application/xhtml+xml",
        "application/vnd.wap.xhtml+xml",
    )

    data class Parsed(
        val url: String,
        val fileName: String,
        val size: Long,
        val referer: String,
        val headers: Map<String, String>,
        val kind: PendingDownload.Kind,
    )

    fun isHandoffAction(action: String?): Boolean {
        val a = action ?: return false
        return a == ACTION_SEND || a == ACTION_SEND_MULTIPLE || a == ACTION_VIEW || a == ACTION_DOWNLOAD
    }

    fun isBrowseMime(mime: String?): Boolean {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        return m in BROWSE_MIME
    }

    fun isDownloadMime(mime: String?): Boolean {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        if (m.isEmpty() || m == "*/*") return false
        if (isBrowseMime(m)) return false
        return m.startsWith("video/") ||
            m.startsWith("audio/") ||
            m.startsWith("image/") ||
            m.startsWith("application/") ||
            m.startsWith("font/") ||
            m.startsWith("model/") ||
            m.startsWith("multipart/") ||
            m == "text/plain" ||
            m == "text/csv"
    }

    /**
     * An incoming VIEW/DOWNLOAD of a real file from another app should show the
     * confirm popup, not open the in-app browser (or the main Downloads screen).
     * Internal launches and ordinary web pages stay in the browser.
     */
    fun shouldConfirmFromBrowser(
        action: String?,
        url: String?,
        mime: String?,
        isInternalLaunch: Boolean,
    ): Boolean {
        if (isInternalLaunch) return false
        if (action == ACTION_SEND || action == ACTION_SEND_MULTIPLE || action == ACTION_DOWNLOAD) {
            return !urlFrom(action, url, null).isNullOrBlank()
        }
        if (action != ACTION_VIEW) return false
        val u = urlFrom(action, url, null) ?: return false
        if (u.startsWith("magnet:", true)) return false
        if (YtDlp.isSitePage(u)) return false
        if (isDownloadMime(mime) && !isBrowseMime(mime)) return true
        if (DownloadTabPolicy.isLikelyDownloadUrl(u) || YtDlp.looksLikeMedia(u) || YtDlp.isHlsOrDash(u)) return true
        return false
    }

    fun urlFrom(action: String?, dataString: String?, extraText: String?): String? {
        val data = dataString?.trim().orEmpty()
        if (data.startsWith("http://", true) || data.startsWith("https://", true)) return data
        val text = extraText?.trim().orEmpty()
        extractUrl(text)?.let { return it }
        if (text.startsWith("http://", true) || text.startsWith("https://", true)) return text
        if (data.startsWith("magnet:", true)) return data
        return null
    }

    fun parse(
        action: String?,
        dataString: String?,
        extraText: String?,
        mime: String?,
        extras: Map<String, String>,
    ): Parsed? {
        val url = urlFrom(action, dataString, extraText) ?: return null
        if (url.startsWith("magnet:", true)) return null
        val headers = headersFromExtras(extras)
        val referer = firstHeader(headers, "Referer", "Referrer")
        val disp = extra(extras, "content-disposition", "Content-Disposition", "Content-disposition")
        val title = extra(extras, "android.intent.extra.TITLE", "android.intent.extra.SUBJECT")
        val fileName = guessFileName(url, disp, mime, title)
        val size = listOf(
            "content-length", "Content-Length", "Content-length",
            "size", "file_size", "fileSize", "extra_size",
        ).map { parseSize(extra(extras, it)) }.firstOrNull { it > 0 } ?: 0L
        val kind = if (YtDlp.isSitePage(url) || YtDlp.looksLikeMedia(url) || YtDlp.isHlsOrDash(url))
            PendingDownload.Kind.Video else PendingDownload.Kind.File
        return Parsed(
            url = url,
            fileName = fileName,
            size = size,
            referer = referer,
            headers = headers,
            kind = kind,
        )
    }

    fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""", RegexOption.IGNORE_CASE).find(header)
        if (star != null) {
            val raw = star.groupValues[1].trim().trim('"')
            return sanitizeName(decodeRfc5987(raw)).ifBlank { null }
        }
        val fn = Regex("""filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\s]+)""", RegexOption.IGNORE_CASE).find(header)
            ?: return null
        val raw = fn.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()?.trim('"') ?: return null
        return sanitizeName(raw).ifBlank { null }
    }

    fun guessFileName(url: String, disposition: String? = null, mime: String? = null, title: String? = null): String {
        parseContentDisposition(disposition)?.let { return it }
        val titled = title?.trim().orEmpty()
        if (titled.isNotBlank() && !titled.startsWith("http", true) && titled.contains('.')) {
            return sanitizeName(titled.substringAfterLast('/') .substringAfterLast('\\'))
        }
        val path = url.substringBefore('#').substringBefore('?')
        val last = path.substringAfterLast('/').trim()
        val ext = extFromMime(mime)
        if (last.isNotBlank() && last != "/" && last.contains('.')) return sanitizeName(last)
        if (last.isNotBlank() && last != "/") {
            val name = sanitizeName(last)
            return if (ext != null && !name.contains('.')) "$name.$ext" else name
        }
        return if (ext != null) "download.$ext" else "download"
    }

    fun parseSize(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim().replace(",", "")
        s.toLongOrNull()?.let { return if (it > 0) it else 0L }
        val m = Regex("""^([0-9]*\.?[0-9]+)\s*([KMGT]i?B?)?$""", RegexOption.IGNORE_CASE).find(s) ?: return 0L
        val n = m.groupValues[1].toDoubleOrNull() ?: return 0L
        val mul = when (m.groupValues[2].uppercase()) {
            "K", "KB", "KIB" -> 1024.0
            "M", "MB", "MIB" -> 1024.0 * 1024.0
            "G", "GB", "GIB" -> 1024.0 * 1024.0 * 1024.0
            "T", "TB", "TIB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        val bytes = (n * mul).toLong()
        return if (bytes > 0) bytes else 0L
    }

    fun headersFromExtras(extras: Map<String, String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        extra(extras, "com.android.browser.headers")?.let { out.putAll(parseHeaderBlock(it)) }
        extra(extras, "headers")?.let { if (it.contains(':')) out.putAll(parseHeaderBlock(it)) }
        cookieOf(extras)?.let { out["Cookie"] = it }
        extra(extras, "User-Agent", "User-agent", "user-agent", "userAgent", "ua")?.let { out["User-Agent"] = it }
        extra(extras, "Referer", "Referrer", "referer", "referrer")?.let { out["Referer"] = it }
        extra(extras, "Origin", "origin")?.let { out["Origin"] = it }
        return out.filterValues { it.isNotBlank() }
    }

    fun parseHeaderBlock(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        raw.split('\n', '\r', ';').map { it.trim() }.filter { it.contains(':') }.forEach { line ->
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':').trim()
            if (key.isNotBlank() && value.isNotBlank()) {
                val canon = when (key.lowercase()) {
                    "cookie", "cookies" -> "Cookie"
                    "user-agent" -> "User-Agent"
                    "referer", "referrer" -> "Referer"
                    "origin" -> "Origin"
                    else -> key
                }
                out[canon] = value
            }
        }
        return out
    }

    private fun cookieOf(extras: Map<String, String>): String? =
        extra(extras, "Cookie", "cookie", "Cookies", "cookies")

    private fun extra(map: Map<String, String>, vararg keys: String): String? {
        val lower = map.entries.associate { it.key.lowercase() to it.value }
        for (k in keys) {
            val v = map[k] ?: lower[k.lowercase()]
            if (!v.isNullOrBlank()) return v.trim()
        }
        return null
    }

    private fun firstHeader(headers: Map<String, String>, vararg keys: String): String {
        val lower = headers.entries.associate { it.key.lowercase() to it.value }
        for (k in keys) {
            val v = headers[k] ?: lower[k.lowercase()]
            if (!v.isNullOrBlank()) return v
        }
        return ""
    }

    fun extFromMime(mime: String?): String? {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        return when (m) {
            "video/mp4", "video/mpeg" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/aac" -> "m4a"
            "audio/ogg" -> "ogg"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/vnd.android.package-archive" -> "apk"
            "application/x-7z-compressed" -> "7z"
            "application/x-rar-compressed", "application/vnd.rar" -> "rar"
            "application/gzip" -> "gz"
            "application/x-iso9660-image" -> "iso"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/octet-stream" -> null
            else -> null
        }
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/]+"""), " ").replace(Regex("""[\u0000-\u001f]"""), "").trim()
        return cleaned.trim('.', ' ').ifBlank { "download" }
    }

    fun decodeRfc5987(raw: String): String = try {
        java.net.URLDecoder.decode(raw, Charsets.UTF_8.name())
    } catch (_: Exception) {
        raw
    }
}
