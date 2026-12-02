package com.shekh.bddm.data

import java.io.File

/**
 * Bug 156 diagnostic: the download card only shows the last line of a yt-dlp
 * failure (for example "Error opening output files: Invalid argument"), which
 * hides the ffmpeg lines above it. [detail] keeps the last [DETAIL_LINES] of
 * the raw error so the list can offer "Show details". [leftoverParts] finds
 * the files `--keep-video` leaves after a merge, so a successful download can
 * delete them while a failed one keeps them for Retry.
 */
object YtDlpErrors {
    const val DETAIL_LINES = 40

    /** The one-line text already shown on the card and in the notification. */
    fun shortMessage(raw: String): String =
        raw.lineSequence().lastOrNull { it.isNotBlank() }?.trim()?.take(300)
            ?.ifBlank { null } ?: "Download failed"

    /** Last [maxLines] lines of [raw], trailing blank lines dropped. */
    fun detail(raw: String, maxLines: Int = DETAIL_LINES): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val end = lines.indexOfLast { it.isNotBlank() }
        if (end < 0) return ""
        val start = (end - maxLines + 1).coerceAtLeast(0)
        return lines.subList(start, end + 1).joinToString("\n")
    }

    /**
     * Intermediate files yt-dlp writes next to [finished] when `--keep-video`
     * is on, or when a merge stops before it can delete them: `stem.f<id>.ext`,
     * `stem.temp.ext`, and their `.part` / fragment leftovers. Never the
     * finished file itself, and never another download's files.
     */
    fun leftoverParts(finished: File): List<File> {
        val dir = finished.parentFile ?: return emptyList()
        val stem = finished.nameWithoutExtension
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { isLeftoverPart(it, stem, finished.name) }
    }

    fun isLeftoverPart(file: File, stem: String, finishedName: String): Boolean {
        if (!file.isFile) return false
        if (file.name.equals(finishedName, ignoreCase = true)) return false
        val n = file.name
        val prefix = "$stem."
        if (!n.startsWith(prefix, ignoreCase = true)) return false
        val rest = n.substring(stem.length) // ".f1080p.mp4" or ".temp.mp4"
        return rest.startsWith(".f", ignoreCase = true) ||
            rest.startsWith(".temp.", ignoreCase = true)
    }

    /** Deletes leftover parts beside a finished file. Returns how many were removed. */
    fun cleanupLeftovers(finished: File): Int {
        var n = 0
        leftoverParts(finished).forEach { if (it.delete()) n++ }
        return n
    }
}
