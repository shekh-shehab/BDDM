package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Bug 152: an HLS download interrupted during yt-dlp's final remux was marked Done although
 * the file was raw MPEG-TS named .mp4 (MX Player refused it), and Done cards lost their size
 * after the app restarted.
 */
class Bug152Test {
    private fun res(name: String): File {
        val tmp = Files.createTempDirectory("b152").toFile()
        val out = File(tmp, name)
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { i -> out.outputStream().use { i.copyTo(it) } }
        return out
    }

    /** The state a stopped remux leaves behind: raw MPEG-TS already renamed to the final .mp4 name. */
    private fun rawTsNamedMp4(): File {
        val ts = res("bug152-raw.ts")
        val mp4 = File(ts.parentFile, "Video.mp4")
        assertTrue(ts.renameTo(mp4))
        return mp4
    }

    private val ffmpeg = File("/usr/bin/ffmpeg")
    private val realRemux: (File, File) -> Boolean = { src, dst ->
        val p = ProcessBuilder(listOf(ffmpeg.absolutePath) + VideoFinalizer.remuxArgsFor(src, dst)).redirectErrorStream(true).start()
        p.inputStream.readBytes()
        p.waitFor() == 0
    }
    private val failingRemux: (File, File) -> Boolean = { _, _ -> false }

    // ---- the cause, as reproduced with real yt-dlp 2026.10.26 ----

    @Test
    fun rerunAfterStoppedRemuxSkipsTheFixup() {
        val log = javaClass.classLoader!!.getResourceAsStream("bug152-ytdlp-rerun.log")!!.bufferedReader().readText()
        assertTrue(log.contains("Video.mp4 has already been downloaded"))
        assertFalse(log.contains("FixupM3u8"))
        assertFalse(log.contains("ERROR"))
    }

    // ---- MediaCheck ----

    @Test
    fun detectsRawMpegTsEvenWithAnMp4Name() {
        assertEquals(MediaCheck.Kind.MPEG_TS, MediaCheck.inspect(rawTsNamedMp4()))
    }

    @Test
    fun acceptsRealMp4AndFragmentedMp4() {
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(res("bug152-remuxed.mp4")))
        // Item 179: fragmented MP4 is a complete file, but it is told apart so it can be rewritten.
        assertEquals(MediaCheck.Kind.MP4_FRAGMENTED, MediaCheck.inspect(res("bug152-fragmented.mp4")))
    }

    @Test
    fun rejectsTruncatedEmptyAndMissingFiles() {
        val full = res("bug152-remuxed.mp4")
        val cut = File(full.parentFile, "cut.mp4")
        cut.writeBytes(full.readBytes().copyOf((full.length() * 2 / 3).toInt()))
        assertEquals(MediaCheck.Kind.MP4_BROKEN, MediaCheck.inspect(cut))
        val empty = File(full.parentFile, "empty.mp4").apply { writeBytes(ByteArray(0)) }
        assertEquals(MediaCheck.Kind.EMPTY, MediaCheck.inspect(empty))
        assertEquals(MediaCheck.Kind.MISSING, MediaCheck.inspect(File(full.parentFile, "nope.mp4")))
    }

    @Test
    fun otherContainersAreNotMistakenForTs() {
        val dir = Files.createTempDirectory("b152o").toFile()
        val webm = File(dir, "a.mp4").apply { writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(800)) }
        assertEquals(MediaCheck.Kind.OTHER, MediaCheck.inspect(webm))
        // A lone 0x47 byte is not a TS stream.
        val g = File(dir, "g.mp4").apply { writeBytes(byteArrayOf(0x47) + ByteArray(800) { 1 }) }
        assertEquals(MediaCheck.Kind.OTHER, MediaCheck.inspect(g))
    }

    // ---- interruption scenario ----

    @Test
    fun retryNeverReusesAnUnfinishedFileWithoutFixingIt() {
        assumeTrue(ffmpeg.canExecute())
        val target = rawTsNamedMp4()
        VideoFinalizer.prepareTarget(target, realRemux)
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(target))
        assertNull(target.parentFile.listFiles()!!.firstOrNull { it.name.startsWith(".bddm-remux-") })
    }

    @Test
    fun retryDeletesTheLeftoverWhenItCannotBeFixedSoYtDlpDownloadsAgain() {
        val target = rawTsNamedMp4()
        VideoFinalizer.prepareTarget(target, failingRemux)
        assertFalse(target.exists())
    }

    @Test
    fun retryDeletesATruncatedMp4AndKeepsAGoodOne() {
        val full = res("bug152-remuxed.mp4")
        val cut = File(full.parentFile, "cut.mp4").apply { writeBytes(full.readBytes().copyOf(1000)) }
        VideoFinalizer.prepareTarget(cut, failingRemux)
        assertFalse(cut.exists())
        val len = full.length()
        VideoFinalizer.prepareTarget(full, failingRemux)
        assertEquals(len, full.length())
    }

    @Test
    fun finishRemuxesRawTsIntoARealMp4BeforeDone() {
        assumeTrue(ffmpeg.canExecute())
        val f = rawTsNamedMp4()
        val out = VideoFinalizer.finish(f, realRemux)
        assertEquals(f.absolutePath, out.absolutePath)
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(out))
        assertTrue(out.length() > 0)
    }

    @Test
    fun finishNeverReportsDoneForAFileThatIsNotAVideo() {
        val f = rawTsNamedMp4()
        try {
            VideoFinalizer.finish(f, failingRemux)
            fail("raw MPEG-TS must not become Done")
        } catch (e: VideoFinalizer.NotFinishedException) {
            assertEquals(VideoFinalizer.NOT_FINISHED, e.message)
        }
        assertFalse(f.exists())

        val dir = Files.createTempDirectory("b152f").toFile()
        for (bad in listOf(File(dir, "empty.mp4").apply { writeBytes(ByteArray(0)) }, File(dir, "gone.mp4"))) {
            try { VideoFinalizer.finish(bad, failingRemux); fail(bad.name) } catch (_: VideoFinalizer.NotFinishedException) {}
        }
        val full = res("bug152-remuxed.mp4")
        val cut = File(full.parentFile, "cut.mp4").apply { writeBytes(full.readBytes().copyOf(5000)) }
        try { VideoFinalizer.finish(cut, failingRemux); fail("truncated") } catch (_: VideoFinalizer.NotFinishedException) {}
    }

    @Test
    fun finishKeepsGoodFilesAsTheyAre() {
        val mp4 = res("bug152-remuxed.mp4")
        val len = mp4.length()
        var called = false
        assertEquals(mp4, VideoFinalizer.finish(mp4) { _, _ -> called = true; true })
        assertEquals(len, mp4.length())
        assertFalse(called)
        val mp3 = File(mp4.parentFile, "song.mp3").apply { writeBytes(byteArrayOf(0x49, 0x44, 0x33) + ByteArray(100)) }
        assertEquals(mp3, VideoFinalizer.finish(mp3, failingRemux))
    }

    @Test
    fun aBadRemuxOutputIsNeverSwappedIn() {
        val f = rawTsNamedMp4()
        val garbage: (File, File) -> Boolean = { _, dst -> dst.writeBytes(ByteArray(500) { 7 }); true }
        try { VideoFinalizer.finish(f, garbage); fail() } catch (_: VideoFinalizer.NotFinishedException) {}
        assertNull(f.parentFile.listFiles()!!.firstOrNull { it.name.startsWith(".bddm-remux-") })
    }

    @Test
    fun remuxArgsMatchYtDlpFixup() {
        val a = VideoFinalizer.remuxArgs(File("/x/in.mp4"), File("/x/out.mp4"))
        assertEquals("/x/in.mp4", a[a.indexOf("-i") + 1])
        assertEquals("copy", a[a.indexOf("-c") + 1])
        assertEquals("aac_adtstoasc", a[a.indexOf("-bsf:a") + 1])
        assertEquals("mp4", a[a.indexOf("-f") + 1])
        assertEquals("/x/out.mp4", a.last())
    }

    // ---- item 179: HLS with fMP4 segments is written by yt-dlp as a fragmented MP4 ----

    private fun topBoxes(f: File): List<String> {
        val out = ArrayList<String>()
        java.io.RandomAccessFile(f, "r").use { raf ->
            var pos = 0L
            val h = ByteArray(8)
            while (pos < raf.length()) {
                raf.seek(pos); raf.readFully(h)
                val size = ((h[0].toLong() and 255) shl 24) or ((h[1].toLong() and 255) shl 16) or ((h[2].toLong() and 255) shl 8) or (h[3].toLong() and 255)
                out.add(String(h, 4, 4, Charsets.ISO_8859_1))
                pos += size
            }
        }
        return out
    }

    private fun hasBox(f: File, name: String): Boolean = ffprobeTrace(f).contains("type:'$name'")

    private fun ffprobeTrace(f: File): String {
        val p = ProcessBuilder("/usr/bin/ffprobe", "-v", "trace", f.absolutePath).redirectErrorStream(true).start()
        val t = String(p.inputStream.readBytes())
        p.waitFor()
        return t
    }

    @Test
    fun fragmentedHlsFileFromTheSiteIsNotTreatedAsAFinishedNormalMp4() {
        // Real first 3 fragments of the user's xhamster AV1 HLS download (init + moof/mdat, no sidx/mfra).
        val f = res("item179-hls-fmp4.mp4")
        assertEquals(listOf("ftyp", "moov", "moof", "mdat", "moof", "mdat", "moof", "mdat").take(8), topBoxes(f).take(8))
        assertEquals(MediaCheck.Kind.MP4_FRAGMENTED, MediaCheck.inspect(f))
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(res("bug152-remuxed.mp4")))
    }

    @Test
    fun finishRewritesAFragmentedMp4WithAnIndexAtTheFront() {
        assumeTrue(ffmpeg.canExecute())
        val f = res("item179-hls-fmp4.mp4")
        val out = VideoFinalizer.finish(f, realRemux)
        assertEquals(f.absolutePath, out.absolutePath)
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(out))
        val boxes = topBoxes(out)
        assertFalse(boxes.toString(), boxes.contains("moof"))
        assertTrue(boxes.toString(), boxes.indexOf("moov") < boxes.indexOf("mdat"))
        assertTrue("keyframe table", hasBox(out, "stss"))
        assertNull(out.parentFile.listFiles()!!.firstOrNull { it.name.startsWith(".bddm-remux-") })
        // still has both streams
        val p = ProcessBuilder("/usr/bin/ffprobe", "-v", "error", "-show_entries", "stream=codec_type", "-of", "csv=p=0", out.absolutePath).start()
        assertEquals(setOf("video", "audio"), String(p.inputStream.readBytes()).trim().lines().toSet())
        // and ffmpeg can start from the middle
        val s = ProcessBuilder("/usr/bin/ffmpeg", "-v", "error", "-ss", "5", "-i", out.absolutePath, "-t", "2", "-c", "copy", "-f", "null", "-").redirectErrorStream(true).start()
        assertEquals(String(s.inputStream.readBytes()), 0, s.waitFor())
    }

    @Test
    fun aFragmentedMp4IsKeptWhenTheRewriteFails() {
        val f = res("item179-hls-fmp4.mp4")
        val len = f.length()
        val out = VideoFinalizer.finish(f, failingRemux)
        assertEquals(f.absolutePath, out.absolutePath)
        assertEquals(len, out.length())
        assertEquals(MediaCheck.Kind.MP4_FRAGMENTED, MediaCheck.inspect(out))
        assertNull(f.parentFile.listFiles()!!.firstOrNull { it.name.startsWith(".bddm-remux-") })
    }

    @Test
    fun retryLeavesAFragmentedLeftoverAlone() {
        val f = res("item179-hls-fmp4.mp4")
        VideoFinalizer.prepareTarget(f, failingRemux)
        assertTrue(f.exists())
    }

    @Test
    fun defragArgsCopyStreamsAndPutTheIndexFirst() {
        val a = VideoFinalizer.defragArgs(File("/x/in.mp4"), File("/x/out.mp4"))
        assertEquals("/x/in.mp4", a[a.indexOf("-i") + 1])
        assertEquals("copy", a[a.indexOf("-c") + 1])
        assertEquals("+faststart", a[a.indexOf("-movflags") + 1])
        assertEquals("0", a[a.indexOf("-map") + 1])
        assertFalse(a.contains("aac_adtstoasc"))
        assertFalse(a.joinToString(" ").contains("frag_keyframe"))
        assertEquals("/x/out.mp4", a.last())
        // MPEG-TS remux also writes the index first now
        val t = VideoFinalizer.remuxArgs(File("/x/in.mp4"), File("/x/out.mp4"))
        assertEquals("+faststart", t[t.indexOf("-movflags") + 1])
        assertEquals("aac_adtstoasc", t[t.indexOf("-bsf:a") + 1])
    }

    @Test
    fun remuxArgsForPicksTheRightRecipe() {
        val frag = res("item179-hls-fmp4.mp4")
        val a = VideoFinalizer.remuxArgsFor(frag, File(frag.parentFile, "o.mp4"))
        assertFalse(a.contains("aac_adtstoasc"))
        val ts = rawTsNamedMp4()
        val b = VideoFinalizer.remuxArgsFor(ts, File(ts.parentFile, "o.mp4"))
        assertTrue(b.contains("aac_adtstoasc"))
    }

    // ---- saved jobs after a restart ----

    @Test
    fun runningJobsBecomeInterruptedNeverDone() {
        val saved = listOf(
            VideoJob(id = "a", url = "u", title = "t", status = "Downloading", percent = 99f),
            VideoJob(id = "b", url = "u", title = "t", status = "Queued"),
        )
        val r = VideoJobs.restore(saved) { 0 }
        assertTrue(r.all { it.status == "Error" && it.message == VideoJobs.INTERRUPTED })
    }

    @Test
    fun doneJobsKeepTheirSizeAcrossRestarts() {
        val j = VideoJob(id = "v1", url = "u", title = "t", status = "Done", percent = 100f, file = "/d/Video.mp4",
            total = 52_100_000, dir = "/d", outputName = "Video.mp4")
        val back = VideoJobs.restore(VideoJobs.fromJson(VideoJobs.toJson(listOf(j)))) { 1 }.single()
        assertEquals(52_100_000, back.total)
        assertEquals("/d", back.dir)
        assertEquals("Video.mp4", back.outputName)
        assertTrue(VideoMeta.text(back).contains(formatBytes(52_100_000)))
    }

    @Test
    fun oldSavedDoneJobsReadTheirSizeFromTheFile() {
        val old = """[{"id":"v2","url":"u","title":"t","status":"Done","file":"/d/V.mp4","percent":100}]"""
        val back = VideoJobs.restore(VideoJobs.fromJson(old)) { if (it == "/d/V.mp4") 1234L else 0L }.single()
        assertEquals(1234L, back.total)
    }

    @Test
    fun interruptedJobOffersResumeOnTheSameFile() {
        val j = VideoJob(id = "rq" + System.nanoTime(), url = "u", title = "t", status = "Error",
            message = VideoJobs.INTERRUPTED, dir = "/d", outputName = "Video.mp4", percent = 40f)
        assertEquals("Resume", VideoMeta.retryLabel(j))
        assertEquals("Retry", VideoMeta.retryLabel(j.copy(message = "HTTP Error 403")))
        VideoJobs.add(j)
        try {
            assertTrue(VideoJobs.requeue(j.id))
            val q = VideoJobs.get(j.id)!!
            assertEquals("Queued", q.status)
            assertEquals("Video.mp4", q.outputName)
            assertFalse(VideoJobs.requeue(j.id)) // already queued
        } finally { VideoJobs.remove(j.id) }
    }
}
