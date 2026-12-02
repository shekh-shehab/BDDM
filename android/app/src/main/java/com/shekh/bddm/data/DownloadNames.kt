package com.shekh.bddm.data

import java.io.File

/** Item 136: names and folders for the pre-download dialog. Pure where possible. */
object DownloadNames {
    private val mediaExt = setOf("mp4", "mkv", "webm", "m4v", "mov", "mp3", "m4a", "aac", "opus", "ogg", "ts", "m3u8", "mpd")

    fun fromUrl(url: String): String =
        url.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
            .let { try { java.net.URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it } }
            .let { YtDlpNames.safe(it) }.ifBlank { "download" }

    /** A typed name for a video job: any media extension is replaced by [ext]. */
    fun withExtension(typed: String, ext: String): String {
        val clean = YtDlpNames.safe(typed).ifBlank { "video" }
        val cur = clean.substringAfterLast('.', "").lowercase()
        val stem = if (cur in mediaExt) clean.substringBeforeLast('.') else clean
        return "${stem.ifBlank { "video" }}.$ext"
    }

    /**
     * A typed name for a file: cleaned, and the original extension is kept when
     * the user deleted it ("report" -> "report.pdf").
     */
    fun forFile(typed: String, original: String): String {
        val clean = YtDlpNames.safe(typed)
        if (clean.isBlank()) return original
        val origExt = original.substringAfterLast('.', "")
        val hasExt = clean.contains('.') && clean.substringAfterLast('.').length in 1..5
        return if (!hasExt && origExt.isNotBlank() && origExt.length <= 5) "$clean.$origExt" else clean
    }

    /** Folders offered in the dialog. All live where BDDM may write on Android 11+. */
    fun folderChoices(downloadRoot: File, documentsRoot: File, current: File): List<Pair<String, String>> {
        val base = File(downloadRoot, "BDDM")
        val list = linkedMapOf(
            base.absolutePath to "Download/BDDM",
            File(base, "Videos").absolutePath to "Download/BDDM/Videos",
            File(base, "Music").absolutePath to "Download/BDDM/Music",
            File(base, "Documents").absolutePath to "Download/BDDM/Documents",
            downloadRoot.absolutePath to "Download",
            File(documentsRoot, "BDDM").absolutePath to "Documents/BDDM",
        )
        val cur = current.absolutePath
        val out = mutableListOf<Pair<String, String>>()
        if (cur !in list) out += cur to shortLabel(cur, downloadRoot)
        list.forEach { (path, label) -> out += path to label }
        return out
    }

    fun shortLabel(path: String, downloadRoot: File): String {
        val storage = downloadRoot.parentFile?.absolutePath.orEmpty()
        return if (storage.isNotBlank() && path.startsWith("$storage/")) path.removePrefix("$storage/") else path
    }

    /** Free bytes on the volume holding [dir] (walks up to the first folder that exists). */
    fun freeBytes(dir: File): Long {
        var d: File? = dir
        while (d != null && !d.exists()) d = d.parentFile
        return try { d?.usableSpace ?: 0L } catch (_: Exception) { 0L }
    }
}
