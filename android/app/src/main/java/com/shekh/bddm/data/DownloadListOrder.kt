package com.shekh.bddm.data

import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/** One row in the Downloads list: a video job or a regular file job. */
sealed class DownloadRow {
    abstract val listKey: String
    abstract val addedAt: Long

    data class Video(val job: VideoJob) : DownloadRow() {
        override val listKey get() = "video-" + job.id
        override val addedAt get() = videoStartedMillis(job)
    }

    data class File(val job: Job) : DownloadRow() {
        override val listKey get() = job.id
        override val addedAt get() = fileStartedMillis(job.started)
    }
}

/**
 * When a video job was added, in milliseconds. A missing or zero `started`
 * (old saved items from before the field was stored) stays 0, so those
 * rows keep a stable place at the oldest end of the list.
 */
fun videoStartedMillis(job: VideoJob): Long = job.started.coerceAtLeast(0L)

/**
 * Parses the Go engine's RFC3339 `started` string into milliseconds.
 * Empty or unreadable values become 0, same oldest-end fallback as videos.
 */
fun fileStartedMillis(started: String): Long {
    if (started.isBlank()) return 0L
    return try {
        OffsetDateTime.parse(started.trim()).toInstant().toEpochMilli()
    } catch (_: DateTimeParseException) {
        0L
    }
}

/**
 * Videos and regular files in one list, newest first by when each download
 * was added. Progress updates must not change the order: only the creation
 * timestamp is used, with the list key as a stable tie-breaker.
 */
fun mergeDownloadsByStarted(videos: List<VideoJob>, files: List<Job>): List<DownloadRow> {
    return (videos.map { DownloadRow.Video(it) } + files.map { DownloadRow.File(it) })
        .sortedWith(compareByDescending<DownloadRow> { it.addedAt }.thenBy { it.listKey })
}
