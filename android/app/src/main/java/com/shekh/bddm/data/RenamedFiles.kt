package com.shekh.bddm.data

import android.content.Context
import android.media.MediaScannerConnection
import org.json.JSONObject
import java.io.File

/**
 * Item 158: the download engine keeps the name a file had when it finished, so a file the user
 * renamed on the phone is remembered here (job id -> its path now). Videos made by yt-dlp are
 * kept in [VideoJobs] and do not need this.
 */
object RenamedFiles {
    private const val KEY = "paths"
    private fun sp() = com.shekh.bddm.BDDMApp.instance.getSharedPreferences("bddm_renamed_files", Context.MODE_PRIVATE)

    private fun read(): JSONObject = try { JSONObject(sp().getString(KEY, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    @Synchronized
    fun pathFor(jobId: String): String? = read().optString(jobId).ifBlank { null }

    @Synchronized
    fun set(jobId: String, path: String) { sp().edit().putString(KEY, read().put(jobId, path).toString()).apply() }

    @Synchronized
    fun clear(jobId: String) { val o = read(); if (o.has(jobId)) { o.remove(jobId); sp().edit().putString(KEY, o.toString()).apply() } }

    /** The name to show for a finished engine download. */
    fun displayName(job: Job): String = pathFor(job.id)?.let { File(it).name } ?: job.name

    /** Tells Android's media library the file has a new name (old entry out, new entry in). */
    fun scan(vararg paths: String) {
        try { MediaScannerConnection.scanFile(com.shekh.bddm.BDDMApp.instance, paths, null, null) } catch (_: Exception) {}
    }

    /** Renames a finished video made by yt-dlp. Returns an error message, or null when it worked. */
    fun renameVideo(job: VideoJob, typed: String): String? {
        val file = File(job.file)
        return when (val r = FileRename.rename(file, typed)) {
            is FileRename.Result.Renamed -> {
                VideoJobs.update(job.id, persistNow = true) {
                    it.copy(file = r.file.absolutePath, title = r.file.nameWithoutExtension, outputName = r.file.name)
                }
                scan(file.absolutePath, r.file.absolutePath)
                null
            }
            FileRename.Result.Unchanged -> null
            is FileRename.Result.Failed -> r.message
        }
    }

    /** Renames a finished plain-file download of the engine. Returns an error message, or null when it worked. */
    fun renameJob(job: Job, current: File, typed: String): String? =
        when (val r = FileRename.rename(current, typed)) {
            is FileRename.Result.Renamed -> { set(job.id, r.file.absolutePath); scan(current.absolutePath, r.file.absolutePath); null }
            FileRename.Result.Unchanged -> null
            is FileRename.Result.Failed -> r.message
        }
}
