package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Item 180: a real percentage while "Merging to MP4…" runs. */
class Item180Test {
    @get:Rule val tmp = TemporaryFolder()

    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    // Real ffmpeg -progress output captured while yt-dlp's FixupM3u8 remuxed a 15-minute HLS download.
    @Test
    fun readsOutTimeFromRealFfmpegProgressFile() {
        val text = res("ffmpeg-progress-fixupm3u8.txt")
        assertEquals(900_000_000L, MergeProgress.outTimeUs(text))
        assertEquals(99f, MergeProgress.percent(MergeProgress.outTimeUs(text), 900.0), 0.01f)
    }

    @Test
    fun usesTheLastCompleteBlockAndIgnoresAHalfWrittenLine() {
        val text = "out_time_us=100000000\nprogress=continue\nout_time_us=250000000\nprogress=continue\nout_time_us=999"
        assertEquals(250_000_000L, MergeProgress.outTimeUs(text))
        assertEquals(-1L, MergeProgress.outTimeUs("out_time_us=N/A\nprogress=continue\n"))
        assertEquals(-1L, MergeProgress.outTimeUs(""))
    }

    @Test
    fun percentIsProcessedTimeOverDurationCappedAt99() {
        assertEquals(50f, MergeProgress.percent(450_000_000L, 900.0), 0.01f)
        assertEquals(0f, MergeProgress.percent(0L, 900.0), 0.01f)
        assertEquals(99f, MergeProgress.percent(901_000_000L, 900.0), 0.01f)
        assertEquals(MergeProgress.UNKNOWN, MergeProgress.percent(450_000_000L, 0.0), 0f)
        assertEquals(MergeProgress.UNKNOWN, MergeProgress.percent(-1L, 900.0), 0f)
    }

    @Test
    fun durationComesFromFfmpegsOwnReport() {
        val info = "Input #0, mov,mp4,m4a,3gp,3g2,mj2, from 'x.mp4':\n  Duration: 00:15:00.00, start: 0.000000, bitrate: 20004 kb/s\n"
        assertEquals(900.0, MergeProgress.durationSec(info), 0.001)
        assertEquals(3723.5, MergeProgress.durationSec("  Duration: 01:02:03.50, start: 0.0"), 0.001)
        assertEquals(0.0, MergeProgress.durationSec("  Duration: N/A, start: 1.4, bitrate: N/A"), 0.0)
        assertEquals(0.0, MergeProgress.durationSec(""), 0.0)
    }

    @Test
    fun readsDownloadDestinationsAndMergeTargets() {
        assertEquals("/sdcard/Download/BDDM/Clip.f0.mp4",
            MergeProgress.destinationOf("[download] Destination: /sdcard/Download/BDDM/Clip.f0.mp4"))
        assertNull(MergeProgress.destinationOf("[download]  50.0% of ~ 52.10MiB at  2.10MiB/s ETA 00:20"))
        assertEquals("/sdcard/Download/BDDM/Clip.mp4",
            MergeProgress.mergeTargetOf("[Merger] Merging formats into \"/sdcard/Download/BDDM/Clip.mp4\""))
        assertEquals("/sdcard/Download/BDDM/Clip.mp4",
            MergeProgress.mergeTargetOf("[FixupM3u8] Fixing MPEG-TS in MP4 container of \"/sdcard/Download/BDDM/Clip.mp4\""))
        assertEquals("/sdcard/Download/BDDM/Clip.mp4",
            MergeProgress.mergeTargetOf("[FixupDuplicateMoov] Fixing duplicate MOOV atoms of \"/sdcard/Download/BDDM/Clip.mp4\""))
        assertNull(MergeProgress.mergeTargetOf("[download] Destination: /sdcard/Download/BDDM/Clip.f0.mp4"))
    }

    @Test
    fun mergerReadsTheDownloadedParts() {
        val dir = tmp.newFolder()
        val target = File(dir, "Clip.mp4") // does not exist yet while merging
        File(dir, "Clip.f0.mp4").writeText("v")
        File(dir, "Clip.f1.m4a").writeText("a")
        File(dir, "Clip.temp.mp4").writeText("t")
        File(dir, "Other.f0.mp4").writeText("o")
        val inputs = MergeProgress.inputsFor(target, emptyList())
        assertEquals(listOf("Clip.f0.mp4", "Clip.f1.m4a"), inputs.map { it.name })
    }

    @Test
    fun fixupReadsTheDownloadedFileItself() {
        val dir = tmp.newFolder()
        val target = File(dir, "Clip.mp4").apply { writeText("ts") }
        assertEquals(listOf(target), MergeProgress.inputsFor(target, emptyList()))
    }

    @Test
    fun trackerHasNoPercentUntilAMergeLineAndAKnownDuration() {
        val dir = tmp.newFolder()
        val prog = File(dir, "p.txt")
        val part = File(dir, "Clip.f0.mp4").apply { writeText("v") }
        var probes = 0
        val t = MergeProgressTracker(prog) { probes++; "  Duration: 00:15:00.00, start: 0.0" }
        t.onYtLine("[download] Destination: ${part.absolutePath}")
        prog.writeText("out_time_us=450000000\nprogress=continue\n")
        assertEquals(MergeProgress.UNKNOWN, t.percent(), 0f) // still downloading
        assertEquals(0, probes)

        t.onYtLine("[Merger] Merging formats into \"${File(dir, "Clip.mp4").absolutePath}\"")
        assertTrue(t.isMerging())
        assertFalse(prog.exists()) // an earlier step's progress is not reused
        assertEquals(MergeProgress.UNKNOWN, t.percent(), 0f)
        prog.writeText("out_time_us=450000000\nprogress=continue\n")
        assertEquals(50f, t.percent(), 0.01f)
        assertEquals(1, probes) // duration probed once
    }

    @Test
    fun unknownDurationKeepsThePlainText() {
        val dir = tmp.newFolder()
        val prog = File(dir, "p.txt")
        val t = MergeProgressTracker(prog) { "  Duration: N/A, bitrate: N/A" }
        t.onYtLine("[FixupM3u8] Fixing MPEG-TS in MP4 container of \"${File(dir, "Clip.mp4").absolutePath}\"")
        prog.writeText("out_time_us=450000000\nprogress=continue\n")
        assertEquals(MergeProgress.UNKNOWN, t.percent(), 0f)
        val v = VideoJob(id = "v", url = "u", title = "Clip", status = "Downloading", percent = 100f,
            message = MergeStatus.MERGING, mergePercent = t.percent())
        assertEquals("Video  ·  Merging to MP4…", VideoMeta.text(v))
    }

    @Test
    fun cardShowsMergePercentOnlyWhenKnown() {
        val known = VideoJob(id = "v", url = "u", title = "Clip", status = "Downloading", percent = 100f,
            total = 1_050_000_000, message = MergeStatus.MERGING, mergePercent = 45.7f)
        assertEquals("Video  ·  Merging to MP4… 45%", VideoMeta.text(known))
        val done = known.copy(status = "Done", file = "/x/Clip.mp4", message = "")
        assertFalse(VideoMeta.text(done).contains("45%"))
    }

    @Test
    fun notificationShowsMergePercentWhenKnown() {
        val known = NotifySummary.build(listOf(NotifySummary.Item("Clip.mp4", 0, 0, 0.0, 100f, MergeStatus.MERGING,
            mergePercent = 45f)), 0)
        assertEquals("Merging to MP4… 45%", known.text)
        assertEquals(45, known.percent)
        val unknown = NotifySummary.build(listOf(NotifySummary.Item("Clip.mp4", 0, 0, 0.0, 100f, MergeStatus.MERGING)), 0)
        assertEquals("Merging to MP4…", unknown.text)
        assertEquals(-1, unknown.percent)
    }

    @Test
    fun ytDlpGetsTheProgressOptionForEveryFfmpegStep() {
        assertEquals(listOf("--ppa", "ffmpeg:-progress /data/user/0/com.shekh.bddm/cache/bddm-merge/j1.progress -stats_period 0.5"),
            MergeProgress.ytDlpArgs(File("/data/user/0/com.shekh.bddm/cache/bddm-merge/j1.progress")))
        assertTrue(MergeProgress.ytDlpArgs(File("/data/a b/p.progress")).isEmpty())
        val args = MergeProgress.withProgress(listOf("-y", "-i", "a"), File("/c/p"))
        assertEquals(listOf("-progress", "/c/p", "-stats_period", "0.5", "-y", "-i", "a"), args)
    }
}
