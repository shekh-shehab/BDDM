package com.shekh.bddm.data

import java.io.File

/**
 * Item 180: a real percentage while "Merging to MP4…" runs.
 *
 * yt-dlp runs ffmpeg itself for its post-processing steps (Merger joins video+audio,
 * FixupM3u8 turns MPEG-TS into MP4, ...) and keeps ffmpeg's output to itself, so ffmpeg
 * is asked (via yt-dlp's --ppa) to write its machine-readable progress to a small file
 * per job: `-progress <file>`. That file gets a block every half second with
 * `out_time_us=` (microseconds of video written so far). BDDM's own remux after yt-dlp
 * (bug 152 / item 179) gets the same option.
 *
 * The total length comes from the input ffmpeg is reading: the "[Merger]" /
 * "[FixupM3u8]" line names the output file, and the "[download] Destination:" lines
 * before it name the downloaded parts. ffmpeg's own "Duration:" line for that input
 * gives the length. If the length is not known, no percentage is shown and the card
 * keeps the plain "Merging to MP4…" text.
 */
object MergeProgress {
    /** Unknown merge percentage. */
    const val UNKNOWN = -1f

    /**
     * yt-dlp arguments that make every ffmpeg post-processing step report to [progressFile].
     * Empty when the path has characters yt-dlp's argument splitting would break on; then the
     * card keeps the plain "Merging to MP4…" text.
     */
    fun ytDlpArgs(progressFile: File): List<String> {
        val path = progressFile.absolutePath
        if (path.any { it.isWhitespace() || it == '"' || it == '\'' || it == ':' }) return emptyList()
        return listOf("--ppa", "ffmpeg:-progress $path -stats_period 0.5")
    }

    /** Adds `-progress <file>` (a global ffmpeg option) to BDDM's own remux arguments. */
    fun withProgress(args: List<String>, progressFile: File): List<String> =
        listOf("-progress", progressFile.absolutePath, "-stats_period", "0.5") + args

    private val outTimeUs = Regex("""^out_time_us=(-?\d+)\s*$""")
    private val durationRe = Regex("""Duration:\s*(\d+):(\d\d):(\d\d(?:\.\d+)?)""")
    private val destinationRe = Regex("""\[download\] Destination:\s*(.+?)\s*$""")
    private val mergeTargetRe = Regex("""(?:Merging formats into|Fixing MPEG-TS in MP4 container of|Fixing duplicate MOOV atoms of|Correcting container of|Copying stream of|Fixing video duration of|Destination:)\s*"?(.+?)"?\s*$""")

    /**
     * Microseconds of output written, from the last complete block of an ffmpeg
     * `-progress` file. -1 when there is none yet (or the value is "N/A").
     */
    fun outTimeUs(progressText: String): Long {
        // Only complete lines: the file may be read while ffmpeg is writing a line.
        val complete = progressText.substringBeforeLast('\n', "")
        var last = -1L
        for (line in complete.lineSequence()) {
            val m = outTimeUs.find(line.trim()) ?: continue
            last = m.groupValues[1].toLongOrNull() ?: last
        }
        return if (last < 0) -1L else last
    }

    /** Seconds from ffmpeg's "Duration: HH:MM:SS.xx" line, 0 when missing or "N/A". */
    fun durationSec(ffmpegOutput: String): Double {
        val m = durationRe.find(ffmpegOutput) ?: return 0.0
        val h = m.groupValues[1].toDouble()
        val min = m.groupValues[2].toDouble()
        val s = m.groupValues[3].toDouble()
        return h * 3600 + min * 60 + s
    }

    /** The file a "[download] Destination:" line names, or null. */
    fun destinationOf(line: String): String? = destinationRe.find(line.trim())?.groupValues?.get(1)

    /** The output file named by a post-processing line ("[Merger] Merging formats into …"), or null. */
    fun mergeTargetOf(line: String): String? {
        if (!MergeStatus.isMergeLine(line) && !line.contains("Fixing duplicate MOOV") &&
            !line.contains("Correcting container") && !line.contains("Copying stream")) return null
        return mergeTargetRe.find(line.trim())?.groupValues?.get(1)
    }

    /**
     * Merge percentage (0..99 while running), or [UNKNOWN] when it cannot be computed.
     * Capped at 99: 100% belongs to the finished download.
     */
    fun percent(outTimeUs: Long, durationSec: Double): Float {
        if (outTimeUs < 0 || durationSec <= 0.0 || durationSec.isNaN()) return UNKNOWN
        val p = outTimeUs / 1_000_000.0 / durationSec * 100.0
        return p.coerceIn(0.0, 99.0).toFloat()
    }

    /**
     * The downloaded files ffmpeg reads for the post-processing step that writes [target]:
     * the target itself when it exists (FixupM3u8 rewrites the downloaded file), otherwise
     * the parts "stem.f<id>.ext" (Merger joins video and audio parts). [destinations] are
     * the files named by "[download] Destination:" lines, used when the folder cannot be listed.
     */
    fun inputsFor(target: File, destinations: List<String>): List<File> {
        if (target.isFile && target.length() > 0) return listOf(target)
        val dir = target.parentFile
        val stem = target.name.substringBeforeLast('.')
        val listed = dir?.listFiles()?.filter { f ->
            f.isFile && f.name != target.name && f.name.startsWith("$stem.f") &&
                !f.name.endsWith(".part") && !f.name.endsWith(".ytdl") && !f.name.contains(".temp.")
        }.orEmpty()
        if (listed.isNotEmpty()) return listed.sortedBy { it.name }
        return destinations.map { File(it) }.filter { it.isFile && it.absolutePath != target.absolutePath }
    }
}

/**
 * Item 180: follows one video job's ffmpeg steps. Fed every yt-dlp output line and polled
 * for the current merge percentage. [probeDuration] runs ffmpeg on a file and returns its
 * output (Android: the bundled libffmpeg.so); tests pass a fake.
 */
class MergeProgressTracker(
    val progressFile: File,
    private val probeDuration: (File) -> String,
) {
    private val destinations = mutableListOf<String>()
    private var merging = false
    private var inputs: List<File> = emptyList()
    private var duration = 0.0
    private var probed = false

    /** True once a post-processing ("Merging to MP4…") line was seen. */
    @Synchronized fun isMerging(): Boolean = merging

    @Synchronized
    fun onYtLine(line: String) {
        MergeProgress.destinationOf(line)?.let { if (it !in destinations) destinations.add(it) }
        val target = MergeProgress.mergeTargetOf(line) ?: return
        merging = true
        inputs = MergeProgress.inputsFor(File(target), destinations.toList())
        probed = false
        duration = 0.0
        // A new ffmpeg step starts: ignore what an earlier step left in the progress file.
        progressFile.delete()
    }

    /** BDDM's own remux of [src] (after yt-dlp) is a merge step too. */
    @Synchronized
    fun onOwnRemux(src: File) {
        merging = true
        inputs = listOf(src)
        probed = false
        duration = 0.0
        progressFile.delete()
    }

    /** Current merge percentage, or [MergeProgress.UNKNOWN]. */
    fun percent(): Float {
        val dur: Double
        val files: List<File>
        synchronized(this) {
            if (!merging) return MergeProgress.UNKNOWN
            files = inputs
            if (!probed) {
                probed = true
                duration = files.asSequence()
                    .map { f -> try { MergeProgress.durationSec(probeDuration(f)) } catch (_: Throwable) { 0.0 } }
                    .filter { it > 0.0 }
                    .maxOrNull() ?: 0.0
            }
            dur = duration
        }
        if (dur <= 0.0) return MergeProgress.UNKNOWN
        val text = try { if (progressFile.isFile) progressFile.readText() else "" } catch (_: Throwable) { "" }
        return MergeProgress.percent(MergeProgress.outTimeUs(text), dur)
    }

    fun cleanup() {
        progressFile.delete()
    }
}
