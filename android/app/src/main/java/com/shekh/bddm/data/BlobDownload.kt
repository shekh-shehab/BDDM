package com.shekh.bddm.data

/**
 * Item 185: names for files a web page builds inside itself (blob: and data: links), for
 * example the "Download as ZIP" button of an online tool. Pure logic, no Android classes,
 * so it can be unit-tested on the JVM.
 */
object BlobDownload {
    private val MIME_EXT = mapOf(
        "application/zip" to "zip", "application/x-zip-compressed" to "zip", "application/x-zip" to "zip",
        "application/x-7z-compressed" to "7z", "application/vnd.rar" to "rar", "application/x-rar-compressed" to "rar",
        "application/gzip" to "gz", "application/x-gzip" to "gz", "application/x-tar" to "tar",
        "application/pdf" to "pdf", "application/json" to "json", "application/xml" to "xml", "text/xml" to "xml",
        "application/vnd.android.package-archive" to "apk",
        "application/msword" to "doc",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/epub+zip" to "epub",
        "text/plain" to "txt", "text/html" to "html", "text/csv" to "csv", "text/css" to "css",
        "text/javascript" to "js", "application/javascript" to "js", "text/markdown" to "md", "text/calendar" to "ics",
        "image/jpeg" to "jpg", "image/jpg" to "jpg", "image/pjpeg" to "jpg", "image/png" to "png", "image/x-png" to "png",
        "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg", "image/bmp" to "bmp",
        "image/avif" to "avif", "image/heic" to "heic", "image/heif" to "heif", "image/tiff" to "tiff",
        "image/x-icon" to "ico", "image/vnd.microsoft.icon" to "ico",
        "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv", "video/quicktime" to "mov",
        "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/wav" to "wav", "audio/x-wav" to "wav",
        "audio/ogg" to "ogg", "audio/mp4" to "m4a", "audio/aac" to "aac", "audio/webm" to "weba", "audio/flac" to "flac",
        "application/octet-stream" to "bin",
    )

    /** "application/zip;charset=x" -> "application/zip". */
    fun cleanMime(mime: String?): String = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    fun extensionForMime(mime: String?): String? = MIME_EXT[cleanMime(mime)]

    private val HAS_EXT = Regex("""\.[A-Za-z0-9]{1,8}$""")

    /** Removes folders, characters Android or Windows reject, control characters and over-long names. */
    fun cleanName(raw: String?): String {
        var s = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        s = s.replace(Regex("""[\u0000-\u001f\u007f:*?"<>|]"""), "_").trim().trim('.').trim()
        if (s.length > 150) {
            val ext = if (HAS_EXT.containsMatchIn(s)) s.substring(s.lastIndexOf('.')) else ""
            s = s.substring(0, 150 - ext.length) + ext
        }
        return s
    }

    /** The name from a Content-Disposition value (filename*=UTF-8''... wins over filename="..."). */
    fun dispositionName(disposition: String?): String? {
        val d = disposition?.trim().orEmpty()
        if (d.isEmpty()) return null
        Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE).find(d)?.let { m ->
            val cs = m.groupValues[1].ifBlank { "UTF-8" }
            val v = m.groupValues[2].trim().trim('"')
            val decoded = try {
                String(com.shekh.bddm.browser.LongPressMenu.percentDecode(v), charset(cs))
            } catch (_: Exception) { v }
            cleanName(decoded).ifBlank { null }?.let { return it }
        }
        Regex("""filename\s*=\s*("([^"]*)"|[^;]+)""", RegexOption.IGNORE_CASE).find(d)?.let { m ->
            val v = (if (m.groupValues[2].isNotEmpty()) m.groupValues[2] else m.groupValues[1]).trim().trim('"')
            cleanName(v).ifBlank { null }?.let { return it }
        }
        return null
    }

    /**
     * The file name to save under. Order: the page's own name (the link's download="..." attribute),
     * then the Content-Disposition name, then "download". A name without an extension gets one from
     * the file's MIME type (the blob's own type, then the type the browser reported).
     */
    fun fileName(hint: String?, disposition: String?, blobMime: String?, reportedMime: String? = null): String {
        val named = cleanName(hint).ifBlank { cleanName(dispositionName(disposition)) }
        val ext = extensionForMime(blobMime) ?: extensionForMime(reportedMime)
        if (named.isNotEmpty()) {
            if (HAS_EXT.containsMatchIn(named) || ext == null || ext == "bin") return named
            return "$named.$ext"
        }
        return "download." + (ext ?: "bin")
    }

    /** Name for a data: link: the page's name, otherwise "download" plus the extension for its MIME type. */
    fun dataFileName(hint: String?, dataMime: String?): String = fileName(hint, null, dataMime)
}
