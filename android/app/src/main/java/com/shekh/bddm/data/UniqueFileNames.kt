package com.shekh.bddm.data

import java.io.File
import java.net.URL

/**
 * Item 127: every selected download gets its own file. Two videos that share a
 * page title or a generic name like index.mp4 must not overwrite each other,
 * and two different links are never treated as the same just because the path
 * without the query string looks identical.
 */
object UniqueFileNames {
    private val lock = Any()
    /** Reserved stems (dir|stem, lower-case) for downloads that have been queued but have not finished writing yet. */
    private val reserved = HashSet<String>()

    private val GENERIC = setOf(
        "master", "manifest", "index", "playlist", "stream", "play", "live",
        "video", "download", "get", "file", "media", "chunklist", "prog_index",
        "default", "output", "movie", "clip", "hls", "dash", "videos", "streams",
    )
    private val ID_KEYS = setOf(
        "id", "v", "video", "video_id", "videoid", "vid", "post", "post_id", "postid",
        "clip", "clip_id", "media", "media_id", "mid", "hid", "uid", "fid", "file_id",
        "content", "content_id",
    )

    fun resetForTests() { synchronized(lock) { reserved.clear() } }

    /**
     * A short id taken from the link so two URLs that only differ by a video id
     * (or a path folder) get different names. Token-only query strings are not
     * used as the name; the full URL is still used when allocating a unique file.
     */
    fun distinguisher(url: String): String {
        val q = url.substringAfter('?', "").substringBefore('#')
        if (q.isNotEmpty()) {
            val params = q.split('&').mapNotNull { kv ->
                val k = kv.substringBefore('=').lowercase()
                val v = kv.substringAfter('=', "").trim()
                if (k.isBlank() || v.isBlank()) null else k to v
            }
            params.firstOrNull { it.first in ID_KEYS }?.second?.let { id ->
                val clean = id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(16)
                if (clean.length >= 2) return clean
            }
        }
        val path = try { URL(url).path } catch (_: Exception) {
            url.substringAfter("://", url).substringAfter('/').substringBefore('?').substringBefore('#')
        }
        val parts = path.split('/').filter { it.isNotEmpty() }
        for (seg in parts.asReversed()) {
            val raw = seg.substringBeforeLast('.')
            val stem = raw.lowercase()
            if (stem.isBlank() || stem in GENERIC) continue
            if (stem.matches(Regex("""^\d{3,4}p?$"""))) continue
            val clean = raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(16)
            if (clean.length >= 2) return clean
        }
        return ""
    }

    fun suggested(title: String, url: String, height: Int = 0, ext: String = "mp4"): String {
        val urlName = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val urlStem = YtDlpNames.safe(urlName.substringBeforeLast('.'))
        val cleanTitle = YtDlpNames.safe(title)
        val titleIsUsable = !(cleanTitle.isBlank() || cleanTitle.equals(urlName, true) || cleanTitle.equals(urlStem, true) ||
            cleanTitle.startsWith("http"))
        var base = (if (titleIsUsable) cleanTitle else urlStem).ifBlank { "video" }
        // Item 157: a real title is the name ("Fool Night - Episode 1.mp4"), not "... 127d7571d04dc09c". Two files with
        // the same title get " (1)" from [allocate]. The short id from the link is only used when the name
        // itself came from the link or is "video", so unnamed downloads from different links stay apart.
        if (!titleIsUsable) {
            val tag = distinguisher(url)
            if (tag.isNotBlank() && !base.contains(tag, ignoreCase = true)) base = "$base $tag"
        }
        val q = if (height > 0 && !base.contains("${height}p")) " ${qualityLabel(height)}" else ""
        val e = ext.trimStart('.').ifBlank { "mp4" }
        return "$base$q.$e"
    }

    private fun qualityLabel(h: Int) = MediaGrouping.qualityLabel(h)

    /**
     * Returns a name that is not already a file in [dir] and is not reserved
     * by another download that has been queued in this process. Call [release]
     * when the download finishes or fails.
     */
    fun allocate(dir: File, wanted: String): String {
        val raw = wanted.substringAfterLast('/').ifBlank { "video" }
        val ext = if (raw.contains('.')) raw.substringAfterLast('.') else "mp4"
        val stem0 = YtDlpNames.safe(raw.substringBeforeLast('.')).ifBlank { "video" }
        synchronized(lock) {
            var stem = stem0
            var n = 1
            while (taken(dir, stem, ext)) {
                stem = "$stem0 ($n)"
                n++
            }
            reserved.add(key(dir, stem))
            return "$stem.$ext"
        }
    }

    fun release(dir: File, name: String) {
        val stem = name.substringAfterLast('/').substringBeforeLast('.')
        synchronized(lock) { reserved.remove(key(dir, stem)) }
    }

    private fun taken(dir: File, stem: String, ext: String): Boolean {
        if (reserved.contains(key(dir, stem))) return true
        if (File(dir, "$stem.$ext").exists()) return true
        if (File(dir, "$stem.$ext.part").exists()) return true
        val files = dir.listFiles() ?: return false
        return files.any { it.nameWithoutExtension.equals(stem, true) }
    }

    private fun key(dir: File, stem: String) = dir.absolutePath.lowercase() + "|" + stem.lowercase()

}
