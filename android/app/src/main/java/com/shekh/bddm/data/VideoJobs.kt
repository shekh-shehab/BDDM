package com.shekh.bddm.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A video download run by yt-dlp, shown in the Downloads list (the Go engine only knows plain files). */
data class VideoJob(
    val id: String,
    val url: String,
    val title: String,
    val status: String = "Queued", // Queued | Downloading | Done | Error | Cancelled
    val percent: Float = 0f,
    val eta: Long = 0,
    val message: String = "",
    val file: String = "",
    val referer: String = "",
    val format: String = "best",
    val started: Long = System.currentTimeMillis(),
    val speed: Double = 0.0,      // bytes/s
    val total: Long = 0,          // bytes, 0 = unknown
    val attempt: Int = 1,
    val dir: String = "",
    val outputName: String = "",
    val cookie: String = "",
    val userAgent: String = "",
    val origin: String = "",
    val part: Int = 0,               // item 135: HLS part being fetched
    val parts: Int = 0,              // item 135: number of HLS parts, 0 = not a stream
    val totalEstimated: Boolean = false, // item 132: total is yt-dlp's (stabilised) guess
    val errorDetail: String = "",    // bug 156: last lines of the yt-dlp/ffmpeg error
    val titlePending: Boolean = false, // item 151: started before the title was known; renamed when it arrives
    val infoTitle: String = "",        // item 151: the real title once the video details arrived
    val mergePercent: Float = -1f,     // item 180: progress of "Merging to MP4…", -1 = not known
) {
    val doneBytes: Long get() = if (total > 0) (total * percent / 100f).toLong() else 0
    val active get() = status == "Queued" || status == "Downloading"
}

object VideoJobs {
    private val _jobs = MutableStateFlow<List<VideoJob>>(emptyList())
    val jobs: StateFlow<List<VideoJob>> = _jobs
    private var sp: SharedPreferences? = null
    private const val MAX = 60

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("bddm_video_jobs", Context.MODE_PRIVATE)
        _jobs.value = restore(load()) { path -> File(path).let { if (it.isFile) it.length() else 0L } }
        persist()
    }

    @Synchronized
    fun add(job: VideoJob) {
        _jobs.value = (listOf(job) + _jobs.value.filter { it.id != job.id }).take(MAX)
        persist()
    }

    @Synchronized
    fun update(id: String, persistNow: Boolean = false, f: (VideoJob) -> VideoJob) {
        _jobs.value = _jobs.value.map { if (it.id == id) f(it) else it }
        if (persistNow) persist()
    }

    @Synchronized
    fun remove(id: String) {
        _jobs.value = _jobs.value.filter { it.id != id }
        persist()
    }

    fun get(id: String): VideoJob? = _jobs.value.firstOrNull { it.id == id }

    private fun persist() {
        sp?.edit()?.putString("jobs", toJson(_jobs.value))?.apply()
    }

    private fun load(): List<VideoJob> = fromJson(sp?.getString("jobs", "[]") ?: "[]")

    const val INTERRUPTED = "Interrupted"

    /**
     * After the app restarts: anything that was running is no longer running and must never
     * look finished (bug 152), so it becomes an "Interrupted" error with Resume. Done jobs
     * saved before 1.7.6 had no size; it is read back from the file.
     */
    fun restore(saved: List<VideoJob>, fileSize: (String) -> Long): List<VideoJob> = saved.map {
        when {
            it.active -> it.copy(status = "Error", message = INTERRUPTED, speed = 0.0, eta = 0)
            it.status == "Done" && it.total <= 0 && it.file.isNotBlank() -> it.copy(total = fileSize(it.file).coerceAtLeast(0))
            else -> it
        }
    }

    /** Bug 152: the size, folder and file name are saved too, so Done cards keep their size and Resume reuses the name. */
    fun toJson(list: List<VideoJob>): String {
        val a = JSONArray()
        list.forEach { j ->
            a.put(JSONObject().put("id", j.id).put("url", j.url).put("title", j.title).put("status", j.status)
                .put("message", j.message).put("file", j.file).put("referer", j.referer).put("format", j.format)
                .put("started", j.started).put("percent", j.percent.toDouble())
                .put("total", j.total).put("dir", j.dir).put("outputName", j.outputName)
                .put("errorDetail", j.errorDetail)
                .put("titlePending", j.titlePending).put("infoTitle", j.infoTitle))
        }
        return a.toString()
    }

    fun fromJson(json: String): List<VideoJob> = try {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            VideoJob(
                id = o.optString("id"), url = o.optString("url"), title = o.optString("title"),
                status = o.optString("status", "Error"), percent = o.optDouble("percent", 0.0).toFloat(),
                message = o.optString("message"), file = o.optString("file"), referer = o.optString("referer"),
                format = o.optString("format", "best"), started = o.optLong("started"),
                total = o.optLong("total", 0L), dir = o.optString("dir"), outputName = o.optString("outputName"),
                errorDetail = o.optString("errorDetail"),
                titlePending = o.optBoolean("titlePending", false), infoTitle = o.optString("infoTitle"),
            ).takeIf { it.id.isNotBlank() }
        }
    } catch (_: Exception) { emptyList() }

    /**
     * Retry/Resume keeps the same job, folder and file name, so yt-dlp continues from its
     * partial file instead of starting a new copy. Returns false if the job is gone or running.
     */
    @Synchronized
    fun requeue(id: String): Boolean {
        val j = get(id) ?: return false
        if (j.active) return false
        update(id, persistNow = true) { it.copy(status = "Queued", message = "", errorDetail = "", speed = 0.0, eta = 0, attempt = 1) }
        return true
    }
}
