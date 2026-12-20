package com.shekh.bddm.data

/**
 * Item 200: files a page builds itself and opens in a new tab (report PDFs made as blob: or data: links).
 * Pure logic, no Android classes, so it can be unit-tested on the JVM.
 */
object PageFiles {
    /** Types a browser shows as a page, so they are not treated as files. */
    private val PAGE_TYPES = setOf("text/html", "application/xhtml+xml")

    /** The MIME type of a data: URL ("data:application/pdf;base64,..." -> "application/pdf"); "" if none. */
    fun dataMime(url: String?): String {
        val u = url?.trim() ?: return ""
        if (!u.startsWith("data:", true)) return ""
        val rest = u.substring(5)
        val end = rest.indexOfFirst { it == ',' || it == ';' }
        val m = if (end < 0) rest else rest.substring(0, end)
        return m.trim().lowercase()
    }

    /**
     * True for a data: URL that holds a file WebView cannot show as a page, such as a PDF.
     * Pages (HTML), images, audio, video, plain text and data: URLs without a type are left alone.
     */
    fun isDataFile(url: String?): Boolean {
        val m = dataMime(url)
        if (m.isEmpty() || m in PAGE_TYPES) return false
        if (m.startsWith("image/") || m.startsWith("audio/") || m.startsWith("video/") || m.startsWith("text/")) return false
        return m.startsWith("application/")
    }

    /** True when a blob: or data: file of this MIME type is a document/file, not a page. */
    fun isFileMime(mime: String?): Boolean {
        val m = BlobDownload.cleanMime(mime)
        return m !in PAGE_TYPES
    }

    /** A Content-Disposition value carrying the page's file name, or null. */
    fun dispositionFor(name: String?): String? {
        val n = BlobDownload.cleanName(name).replace('"', '_')
        return if (n.isEmpty()) null else "attachment; filename=\"$n\""
    }
}
