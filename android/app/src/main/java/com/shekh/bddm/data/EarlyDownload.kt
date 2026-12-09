package com.shekh.bddm.data

import java.io.File

/**
 * Item 151: while the Add download sheet is still "Reading video details…", a YouTube / TikTok /
 * Instagram / Facebook link already offers one button that starts the download straight away
 * (best quality up to 1080p on YouTube, best available elsewhere). This file holds the pure
 * rules: what the button says and downloads, and how a video started without its title gets
 * its real name once the details arrive.
 */
object EarlyDownload {
    /** What the early button shows and which quality it starts. */
    data class Offer(val qualityId: String, val title: String, val hint: String)

    const val YOUTUBE_HEIGHT = 1080

    fun offer(site: LinkPaste.Site): Offer = when (site) {
        LinkPaste.Site.YouTube -> Offer(
            qualityId = "res:$YOUTUBE_HEIGHT",
            title = "Download ${YOUTUBE_HEIGHT}p",
            hint = "Starts now with the best quality up to ${YOUTUBE_HEIGHT}p. No need to wait for the list.",
        )
        else -> Offer(
            qualityId = "best",
            title = "Download best quality",
            hint = "Starts now with the best quality ${site.label} has. No need to wait for the list.",
        )
    }

    /**
     * yt-dlp's format choice for a video quality id (moved here from YtDlp.download so it can be
     * tested): "best", "res:<n>" (best stream whose shorter side is at most n, see [sortOrder]),
     * "h:<height>" (best stream up to that height) or an exact format id.
     */
    fun selector(formatId: String): String = when {
        formatId == "best" || formatId.isBlank() || formatId.startsWith("res:") -> "bv*+ba/b"
        formatId.startsWith("h:") -> {
            val h = formatId.removePrefix("h:").toIntOrNull() ?: 0
            "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b"
        }
        else -> "$formatId+ba/$formatId/bv*+ba/b"
    }

    /**
     * Extra yt-dlp sort order for "res:<n>": yt-dlp's `res` is the shorter side, so a vertical 1080x1920
     * Short counts as 1080p (a plain height filter would drop it to 608x1080). Null for other ids.
     */
    fun sortOrder(formatId: String): String? =
        formatId.takeIf { it.startsWith("res:") }?.let { id -> id.removePrefix("res:").toIntOrNull()?.takeIf { it > 0 }?.let { "res:$it" } }

    /**
     * A video started before its title was known is saved under a name made from the link. When the
     * title arrives, a finished [file] is renamed to the title-based name (never over another file).
     * Returns the new file, or null when nothing needs to change or the rename was not possible.
     */
    fun renameFinished(file: File, title: String, url: String): File? {
        val clean = title.trim()
        if (clean.isBlank() || !file.isFile) return null
        val dir = file.parentFile ?: return null
        val wanted = UniqueFileNames.suggested(clean, url, ext = file.extension.ifBlank { "mp4" })
        if (wanted.equals(file.name, ignoreCase = true)) return null
        val unique = UniqueFileNames.allocate(dir, wanted)
        try {
            if (unique.equals(file.name, ignoreCase = true)) return null
            return when (val r = FileRename.rename(file, unique)) {
                is FileRename.Result.Renamed -> r.file
                else -> null
            }
        } finally {
            UniqueFileNames.release(dir, unique)
        }
    }
}
