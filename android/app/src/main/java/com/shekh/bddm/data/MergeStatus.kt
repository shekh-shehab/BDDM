package com.shekh.bddm.data

/**
 * Item 178: the line shown on the download card and the notification after the
 * file has been fetched, while BDDM joins segments or remuxes to MP4.
 */
object MergeStatus {
    const val MERGING = "Merging to MP4…"
    const val FINISHING = "Finishing…"

    /** Status for a yt-dlp progress line, or blank if download is still in progress. */
    fun fromYtLine(line: String): String {
        if (isMergeLine(line)) return MERGING
        if (line.contains("ExtractAudio") || line.startsWith("[BDDM]")) return FINISHING
        return ""
    }

    fun isMergeLine(line: String): Boolean =
        line.contains("[Merger]") ||
            line.contains("[FixupM3u8]") ||
            line.contains("[VideoRemuxer]") ||
            line.contains("Merging")

    fun isMerging(message: String): Boolean = message == MERGING
}
