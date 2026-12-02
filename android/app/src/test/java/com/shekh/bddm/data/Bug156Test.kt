package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Bug 156: a MegaPlay merge failed with only the last yt-dlp line on the card
 * ("ERROR: Postprocessing: Error opening output files: Invalid argument"),
 * hiding the ffmpeg lines above it. Parts that had already downloaded should
 * be kept for Retry, and cleaned up after a successful merge.
 */
class Bug156Test {

    private val typicalError = """
        [download] Destination: /sdcard/Download/BDDM/File 185430 - MegaPlay.f1080p.mp4
        [download] 100% of  362.00MiB
        [download] Destination: /sdcard/Download/BDDM/File 185430 - MegaPlay.faac-Japanese.mp4
        [download] 100% of   38.80MiB
        [Merger] Merging formats into "/sdcard/Download/BDDM/File 185430 - MegaPlay.mp4"
        [debug] ffmpeg command line: ffmpeg -y -loglevel repeat+info -i 'file:/sdcard/Download/BDDM/File 185430 - MegaPlay.f1080p.mp4' -i 'file:/sdcard/Download/BDDM/File 185430 - MegaPlay.faac-Japanese.mp4' -c copy -map 0:v:0 -map 1:a:0 -bsf:a:0 aac_adtstoasc -movflags +faststart 'file:/sdcard/Download/BDDM/File 185430 - MegaPlay.temp.mp4'
        [AVFormatContext @ 0x1] Unable to choose an output format for 'file:/sdcard/Download/BDDM/File 185430 - MegaPlay.temp.mp4'
        [out#0 @ 0x2] Error initializing the muxer for file:/sdcard/Download/BDDM/File 185430 - MegaPlay.temp.mp4: Invalid argument
        Error opening output file file:/sdcard/Download/BDDM/File 185430 - MegaPlay.temp.mp4.
        ERROR: Postprocessing: Error opening output files: Invalid argument

    """.trimIndent()

    @Test
    fun shortMessageIsTheLastLineTheCardAlreadyShowed() {
        assertEquals(
            "ERROR: Postprocessing: Error opening output files: Invalid argument",
            YtDlpErrors.shortMessage(typicalError),
        )
        assertEquals("Download failed", YtDlpErrors.shortMessage(""))
        assertEquals("Download failed", YtDlpErrors.shortMessage("   \n  \n"))
        assertEquals("x".repeat(300), YtDlpErrors.shortMessage("a\n" + "x".repeat(400)))
    }

    @Test
    fun detailKeepsTheFfmpegLinesAboveTheLastError() {
        val d = YtDlpErrors.detail(typicalError)
        assertTrue(d.contains("Unable to choose an output format"))
        assertTrue(d.contains("Error initializing the muxer"))
        assertTrue(d.contains("ERROR: Postprocessing: Error opening output files: Invalid argument"))
        assertFalse(d.endsWith("\n"))
        // The short card text is still the last line of the details.
        assertEquals(YtDlpErrors.shortMessage(typicalError), d.lineSequence().last())
    }

    @Test
    fun detailKeepsOnlyTheLastFortyLines() {
        val many = (1..60).joinToString("\n") { "line $it" } + "\n\n"
        val d = YtDlpErrors.detail(many)
        val lines = d.lines()
        assertEquals(40, lines.size)
        assertEquals("line 21", lines.first())
        assertEquals("line 60", lines.last())
    }

    @Test
    fun detailHandlesCrlfAndShortLogs() {
        assertEquals("a\nb", YtDlpErrors.detail("a\r\nb\r\n"))
        assertEquals("only", YtDlpErrors.detail("only"))
        assertEquals("", YtDlpErrors.detail("\n\n"))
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
        val j = VideoJob(
            id = "v156", url = "https://example/master.m3u8", title = "File 185430 - MegaPlay",
            status = "Error", message = YtDlpErrors.shortMessage(typicalError),
            dir = "/d", outputName = "File 185430 - MegaPlay.mp4",
            errorDetail = YtDlpErrors.detail(typicalError),
        )
        val back = VideoJobs.fromJson(VideoJobs.toJson(listOf(j))).single()
        assertEquals(j.message, back.message)
        assertTrue(back.errorDetail.contains("Unable to choose an output format"))
        // Older saves without the field still load.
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
