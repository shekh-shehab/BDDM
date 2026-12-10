package com.shekh.bddm.data

/** The small grey line under a video download in the list. Pure for tests. */
object VideoMeta {
    fun text(v: VideoJob): String = buildString {
        val sep = "  ·  "
        append(if (v.format.startsWith("audio:")) "Audio (MP3)" else "Video")
        val running = v.status == "Downloading"
        // Item 178: while joining/remuxing, show only "Merging to MP4…", not a stale 100%.
        val merging = MergeStatus.isMerging(v.message)
        if (running && !merging && v.percent > 0f) append(sep).append(v.percent.toInt()).append("%")
        if (!merging && v.total > 0) {
            append(sep)
            if (running) append(formatBytes(v.doneBytes)).append(" / ")
            if (running && v.totalEstimated) append("~")
            append(formatBytes(v.total))
        }
        // Item 135: HLS downloads say which part is being fetched.
        if (running && !merging && v.parts > 0) append(sep).append("Part ${v.part.coerceIn(0, v.parts)} of ${v.parts}")
        if (running && !merging && v.speed > 0) append(sep).append(formatSpeed(v.speed))
        if (running && !merging && v.eta > 0) append(sep).append(formatEta(v.eta)).append(" left")
        if (v.message.isNotBlank()) append(sep).append(v.message)
        // Item 180: how far the merge/remux is, when ffmpeg reports it.
        if (running && merging && v.mergePercent >= 0f) append(" ").append(v.mergePercent.toInt()).append("%")
        if (v.status == "Done" && v.file.isNotBlank()) append(sep).append(v.file.substringAfterLast('/'))
    }

    /** Bug 152: an interrupted download continues where it stopped. */
    fun retryLabel(v: VideoJob): String =
        if (v.message == VideoJobs.INTERRUPTED && v.outputName.isNotBlank()) "Resume" else "Retry"
}
