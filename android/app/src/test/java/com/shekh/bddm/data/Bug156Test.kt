package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Bug 156: a MegaPlay merge failed with only the last yt-dlp line on the card.
 * 1.7.9 kept that stderr line (youtubedl-android's exception is stderr only).
 * ffmpeg's command and ffmpeg's own stderr appear only with --verbose, and
 * only on stderr — confirmed with a forced merge failure of a local HLS fixture.
 */
class Bug156Test {

    private fun res(name: String): String =
        javaClass.classLoader!!.getResourceAsStream(name)!!.bufferedReader().readText()

    private val typicalError = """
        [download] Destination: /sdcard/Download/BDDM/File 185430 - MegaPlay.f1080p.mp4
        [download] 100% of  362.00MiB
        [Merger] Merging formats into "/sdcard/Download/BDDM/File 185430 - MegaPlay.mp4"
        [debug] ffmpeg command line: ffmpeg -y -loglevel repeat+info -i 'file:video.mp4' -i 'file:audio.mp4' -c copy -map 0:v:0 -map 1:a:0 -bsf:a:0 aac_adtstoasc -movflags +faststart 'file:out.temp.mp4'
        [AVFormatContext @ 0x1] Unable to choose an output format
        ERROR: Postprocessing: Error opening output files: Invalid argument
        Traceback (most recent call last):
          File "yt_dlp/YoutubeDL.py", line 1, in process_info
            self.post_process(...)
        yt_dlp.postprocessor.ffmpeg.FFmpegPostProcessorError: Error opening output files: Invalid argument

    """.trimIndent()

    @Test
    fun shortMessagePrefersTheErrorLineEvenWhenATracebackFollows() {
        assertEquals(
            "ERROR: Postprocessing: Error opening output files: Invalid argument",
            YtDlpErrors.shortMessage(typicalError),
        )
        assertEquals("Download failed", YtDlpErrors.shortMessage(""))
        assertEquals("Download failed", YtDlpErrors.shortMessage("   \n  \n"))
        assertEquals("x".repeat(300), YtDlpErrors.shortMessage("a\n" + "x".repeat(400)))
    }

    @Test
    fun withoutVerboseStderrIsOnlyTheOneLineTheUserSawOn179() {
        val err = res("bug156-noverbose-stderr.txt")
        val out = res("bug156-noverbose-stdout.txt")
        assertEquals(1, err.lineSequence().filter { it.isNotBlank() }.count())
        assertEquals(
            "ERROR: Postprocessing: Error opening output files: Invalid argument",
            YtDlpErrors.shortMessage(err),
        )
        // stdout has the merge line, but not the ffmpeg command or ffmpeg's own error
        assertTrue(out.contains("[Merger] Merging formats into"))
        assertFalse(out.contains("ffmpeg command line"))
        assertFalse(err.contains("ffmpeg command line"))
        assertFalse(out.contains("Error opening output files"))
        // 1.7.9 stored only the exception (stderr), so Show details was this single line.
        assertEquals(YtDlpErrors.shortMessage(err), YtDlpErrors.detail(err).trim())
    }

    @Test
    fun verboseStderrIncludesTheFfmpegCommandAndFfmpegOutput() {
        val err = res("bug156-verbose-stderr.txt")
        val out = res("bug156-verbose-stdout.txt")
        assertTrue("ffmpeg command should be on stderr, not stdout", err.contains("[debug] ffmpeg command line:"))
        assertTrue(err.contains("-map 0:v:0") && err.contains("-bsf:a:0 aac_adtstoasc") && err.contains(".temp.mp4"))
        assertTrue("forced ffmpeg stderr should be on stderr", err.contains("[forced-fail] ffmpeg invoked for merge"))
        assertTrue(err.contains("Unable to choose an output format"))
        assertTrue(err.contains("Error opening output files: Invalid argument"))
        assertFalse("stdout still has no ffmpeg output even with --verbose", out.contains("ffmpeg command line"))
        assertTrue(out.contains("[Merger] Merging formats into"))
        assertTrue(err.lineSequence().filter { it.isNotBlank() }.count() > 1)
    }

    @Test
    fun reportCombinesStdoutAndStderrAndKeepsTheLast150Lines() {
        val err = res("bug156-verbose-stderr.txt")
        val out = res("bug156-verbose-stdout.txt")
        val dir = File("/storage/emulated/0/Download/BDDM")
        val report = YtDlpErrors.report(out, err, dir, "File 185430 - MegaPlay.mp4")
        assertTrue(report.startsWith("Folder: /storage/emulated/0/Download/BDDM\n"))
        assertTrue(report.contains("File: File 185430 - MegaPlay.mp4"))
        assertTrue(report.contains("Storage: internal storage"))
        assertTrue(report.contains("[Merger] Merging formats into"))
        assertTrue(report.contains("[debug] ffmpeg command line:"))
        assertTrue(report.contains("[forced-fail] ffmpeg invoked for merge"))
        assertTrue(report.contains("Unable to choose an output format"))
        assertTrue(report.contains("ERROR: Postprocessing: Error opening output files: Invalid argument"))
        assertEquals(
            "ERROR: Postprocessing: Error opening output files: Invalid argument",
            YtDlpErrors.shortMessage(report),
        )
        val many = (1..200).joinToString("\n") { "line $it" }
        val d = YtDlpErrors.detail(many)
        assertEquals(150, d.lines().size)
        assertEquals("line 51", d.lines().first())
        assertEquals("line 200", d.lines().last())
    }

    @Test
    fun storageKindAndSanitize() {
        assertEquals("internal storage", YtDlpErrors.storageKind("/storage/emulated/0/Download/BDDM"))
        assertEquals("internal storage", YtDlpErrors.storageKind("/sdcard/Download/BDDM"))
        assertEquals("SAF/custom folder", YtDlpErrors.storageKind("content://com.android.externalstorage.documents/tree/primary%3AMovies"))
        assertEquals("SAF/custom folder", YtDlpErrors.storageKind("/storage/ABCD-1234/Download"))
        val dirty = """
            [debug] Command-line config: ['--add-header', 'Cookie:sid=secret123', '--cookies', '/tmp/.bddm-cookies-v1.txt', '--verbose']
            Cookie:sid=secret123
        """.trimIndent()
        val clean = YtDlpErrors.sanitize(dirty)
        assertFalse(clean.contains("secret123"))
        assertFalse(clean.contains("sid="))
        assertTrue(clean.contains("Cookie:(redacted)"))
        assertTrue(clean.contains("--cookies (redacted)"))
    }

    @Test
    fun leftoverPartsAreTheKeepVideoFilesNotTheFinishedOne() {
        val dir = Files.createTempDirectory("b156").toFile()
        val finished = File(dir, "File 185430 - MegaPlay.mp4").apply { writeText("ok") }
        val video = File(dir, "File 185430 - MegaPlay.f1080p.mp4").apply { writeText("v") }
        val audio = File(dir, "File 185430 - MegaPlay.faac-Japanese.mp4").apply { writeText("a") }
        val temp = File(dir, "File 185430 - MegaPlay.temp.mp4").apply { writeText("t") }
        val part = File(dir, "File 185430 - MegaPlay.f720p.mp4.part").apply { writeText("p") }
        val other = File(dir, "Fool Night - Episode 1.mp4").apply { writeText("other") }
        val otherPart = File(dir, "Fool Night - Episode 1.f1080p.mp4").apply { writeText("x") }
        val lookalike = File(dir, "File 185430 - MegaPlay extra.mp4").apply { writeText("no") }

        val parts = YtDlpErrors.leftoverParts(finished).map { it.name }.toSet()
        assertEquals(
            setOf(
                "File 185430 - MegaPlay.f1080p.mp4",
                "File 185430 - MegaPlay.faac-Japanese.mp4",
                "File 185430 - MegaPlay.temp.mp4",
                "File 185430 - MegaPlay.f720p.mp4.part",
            ),
            parts,
        )
        assertFalse(parts.contains(finished.name))
        assertFalse(parts.contains(other.name))
        assertFalse(parts.contains(otherPart.name))
        assertFalse(parts.contains(lookalike.name))

        assertEquals(4, YtDlpErrors.cleanupLeftovers(finished))
        assertTrue(finished.exists())
        assertTrue(other.exists())
        assertTrue(otherPart.exists())
        assertTrue(lookalike.exists())
        assertFalse(video.exists())
        assertFalse(audio.exists())
        assertFalse(temp.exists())
        assertFalse(part.exists())
        assertEquals(0, YtDlpErrors.cleanupLeftovers(finished))
    }

    @Test
    fun errorDetailSurvivesJsonAndIsClearedOnRequeue() {
        val dir = File("/storage/emulated/0/Download/BDDM")
        val detail = YtDlpErrors.report(
            res("bug156-verbose-stdout.txt"),
            res("bug156-verbose-stderr.txt"),
            dir,
            "File 185430 - MegaPlay.mp4",
        )
        val j = VideoJob(
            id = "v156", url = "https://example/master.m3u8", title = "File 185430 - MegaPlay",
            status = "Error", message = YtDlpErrors.shortMessage(detail),
            dir = dir.absolutePath, outputName = "File 185430 - MegaPlay.mp4",
            errorDetail = detail,
        )
        val back = VideoJobs.fromJson(VideoJobs.toJson(listOf(j))).single()
        assertEquals(j.message, back.message)
        assertTrue(back.errorDetail.contains("[debug] ffmpeg command line:"))
        assertTrue(back.errorDetail.contains("Storage: internal storage"))
        val old = """[{"id":"v1","url":"u","title":"t","status":"Error","message":"boom"}]"""
        val loaded = VideoJobs.fromJson(old).single()
        assertEquals("", loaded.errorDetail)
        assertEquals("boom", loaded.message)

        VideoJobs.add(j)
        try {
            assertTrue(VideoJobs.requeue(j.id))
            val q = VideoJobs.get(j.id)!!
            assertEquals("Queued", q.status)
            assertEquals("", q.message)
            assertEquals("", q.errorDetail)
            assertEquals(j.outputName, q.outputName)
        } finally {
            VideoJobs.remove(j.id)
        }
    }
}
