package com.shekh.bddm.data

/**
 * Item 192: "Clear finished" on the Downloads screen. Finished items are taken off the list
 * only; the saved files on the phone are never deleted.
 *
 * Finished means:
 *  - a regular (engine) download that is Done or Error (Paused, Queued, Downloading and
 *    Pending downloads stay, and so do "Later" entries, which live in [LaterStore]);
 *  - a video job that is Done, Error or Cancelled, except one that was interrupted when the
 *    app closed (bug 152): that one still offers Resume, so it stays in the list.
 */
object ClearFinished {

    fun isFinished(job: Job): Boolean = job.status == "Done" || job.status == "Error"

    fun isFinished(v: VideoJob): Boolean =
        !v.active && (v.status == "Done" || v.status == "Error" || v.status == "Cancelled") &&
            !(v.status == "Error" && v.message == VideoJobs.INTERRUPTED)

    fun finishedJobs(jobs: List<Job>): List<Job> = jobs.filter { isFinished(it) }

    fun finishedVideos(videos: List<VideoJob>): List<VideoJob> = videos.filter { isFinished(it) }

    fun count(jobs: List<Job>, videos: List<VideoJob>): Int =
        finishedJobs(jobs).size + finishedVideos(videos).size

    data class Result(val files: Int, val videos: Int) {
        val total: Int get() = files + videos
    }

    /**
     * Removes every finished item from the list. [removeJob] is always called with
     * deleteFile = false, the same as "Remove from list" on the details screen.
     * Returns how many items were removed.
     */
    fun clear(
        jobs: List<Job>,
        videos: List<VideoJob>,
        removeJob: (id: String, deleteFile: Boolean) -> Unit,
        removeVideo: (id: String) -> Unit,
    ): Result {
        val files = finishedJobs(jobs)
        val vids = finishedVideos(videos)
        for (j in files) {
            try { removeJob(j.id, false) } catch (_: Exception) {}
        }
        for (v in vids) {
            try { removeVideo(v.id) } catch (_: Exception) {}
        }
        return Result(files.size, vids.size)
    }

    /** The real removal used by the app: engine list-only delete, rename note cleared, video job dropped. */
    fun clearNow(jobs: List<Job>, videos: List<VideoJob>): Result {
        val r = clear(
            jobs = jobs,
            videos = videos,
            removeJob = { id, deleteFile ->
                check(!deleteFile) { "Clear finished must never delete files" }
                EngineHolder.engine?.delete(id, false)
                // Same as "Remove from list": forget a renamed path, but keep the file.
                try { RenamedFiles.clear(id) } catch (_: Exception) {}
            },
            removeVideo = { id -> VideoJobs.remove(id) },
        )
        EngineHolder.refresh()
        return r
    }
}
