package com.shekh.bddm.data

import java.io.File
import java.io.IOException

/**
 * Bug 156 diagnostic: yt-dlp without --verbose writes only one line to stderr
 * ("ERROR: Postprocessing: Error opening output files: Invalid argument").
 * The ffmpeg command and ffmpeg's own stderr are printed only with --verbose,
 * and only on stderr. youtubedl-android's exception carries stderr alone;
 * stdout (progress, "Merging formats into…") arrives through the callback.
 *
 * [report] builds the Show details text: folder/file/storage header plus the
 * last [DETAIL_LINES] of stdout and stderr, with cookies stripped.
 */
class YtDlpDownloadException(val short: String, val detail: String) : IOException(short)

object YtDlpErrors {
    const val DETAIL_LINES = 150

    /** The one-line text already shown on the card and in the notification. */
    fun shortMessage(raw: String): String {
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n')
            .lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return "Download failed"
        return (lines.lastOrNull { it.startsWith("ERROR:") } ?: lines.last()).take(300)
    }

    /** Last [maxLines] lines of [raw], trailing blank lines dropped. */
    fun detail(raw: String, maxLines: Int = DETAIL_LINES): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val end = lines.indexOfLast { it.isNotBlank() }
        if (end < 0) return ""
        val start = (end - maxLines + 1).coerceAtLeast(0)
        return lines.subList(start, end + 1).joinToString("\n")
    }

    /** stdout first, then stderr, skipping a second copy of stderr if it is already in stdout. */
    fun combineLogs(stdout: String, stderr: String): String {
        val out = stdout.replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        val err = stderr.replace("\r\n", "\n").replace('\r', '\n').trimEnd()
        if (out.isBlank()) return err
        if (err.isBlank()) return out
        if (out.contains(err)) return out
        return out + "\n" + err
    }

    /**
     * Phone built-in shared storage (Download/, /sdcard, /storage/emulated/0)
     * vs a SAF tree or any other custom folder. Never inspect file contents.
     */
    fun storageKind(path: String): String {
        val p = path.replace('\\', '/').lowercase()
        val internal = p.startsWith("/storage/emulated/") ||
            p.startsWith("/sdcard") ||
            p.startsWith("/storage/self/primary") ||
            p.startsWith("/mnt/sdcard")
        return if (internal) "internal storage" else "SAF/custom folder"
    }

    fun contextHeader(dir: File, fileName: String): String {
        val folder = dir.absolutePath
        val name = File(fileName).name.ifBlank { fileName }
        return "Folder: $folder\nFile: $name\nStorage: ${storageKind(folder)}"
    }

    /** Strip cookie header values and --cookies arguments; keep everything else. */
    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return raw
        return raw
            .replace(Regex("(?i)Cookie:\\s*[^\\s'\"]+"), "Cookie:(redacted)")
            .replace(Regex("(?i)--cookies(?:\\s+|['\",\\s]+)[^\\s'\"]+"), "--cookies (redacted)")
    }

    fun report(stdout: String, stderr: String, dir: File, fileName: String, maxLines: Int = DETAIL_LINES): String {
        val body = sanitize(detail(combineLogs(stdout, stderr), maxLines))
        val head = contextHeader(dir, fileName)
        return if (body.isBlank()) head else head + "\n\n" + body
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
