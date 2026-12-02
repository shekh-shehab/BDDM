package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Bug 156: the MegaPlay pieces start with a fake 70-byte 1x1 PNG. On the phone, yt-dlp joined them
 * as they were, ffmpeg 7.1.1 probed each kept part as "png_pipe ... png, rgba 1x1", and
 * "-map 1:a:0" matched nothing ("Failed to set value 1:a:0 ... Invalid argument").
 * The phone's sizes confirm it: 365.57 MiB = the clean 1080p data + 395 pieces x 70 bytes.
 */
class HiddenMediaTest {
    private fun res(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()

    private val png = res("bug156-fake70.png")
    private val video = res("bug156-video.ts")
    private val audio = res("bug156-audio.ts")

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun sha(f: File) = sha(f.readBytes())
    private fun tmp(): File = Files.createTempDirectory("b156h").toFile()

    /** The pieces of a stream: split on packet boundaries, each one behind [prefix]. */
    private fun pieces(ts: ByteArray, count: Int = 3): List<ByteArray> {
        val packets = ts.size / 188
        val per = packets / count
        return (0 until count).map { i ->
            val from = i * per * 188
            val to = if (i == count - 1) ts.size else (i + 1) * per * 188
            ts.copyOfRange(from, to)
        }
    }

    private fun disguised(ts: ByteArray, prefix: ByteArray = png): ByteArray {
        val o = ByteArrayOutputStream()
        pieces(ts).forEach { o.write(prefix); o.write(it) }
        return o.toByteArray()
    }

    @Test
    fun theFakePictureIsA70BytePng() {
        assertEquals(70, png.size)
        assertTrue(HiddenMedia.imageMagic(png))
        assertEquals(70, HiddenMedia.pngEnd(png, 0, png.size))
    }

    @Test
    fun detectsPicturesInFrontOfRealVideoAndLeavesNormalPartsAlone() {
        val d = tmp()
        val hidden = File(d, "a.f1080p.mp4").apply { writeBytes(disguised(video)) }
        val normal = File(d, "b.f1080p.mp4").apply { writeBytes(video) }
        assertEquals(HiddenMedia.Kind.TS, HiddenMedia.kind(hidden))
        assertEquals(HiddenMedia.Kind.NONE, HiddenMedia.kind(normal))
        // a real MP4 / a PNG that is only a picture are not disguised parts
        val onlyPng = File(d, "c.png").apply { writeBytes(png + ByteArray(5000) { 7 }) }
        assertEquals(HiddenMedia.Kind.NONE, HiddenMedia.kind(onlyPng))
        val before = sha(normal)
        assertNull(HiddenMedia.clean(normal))
        assertEquals(before, sha(normal))
    }

    @Test
    fun cleaningRestoresTheExactTsBytesOfEveryPiece() {
        val d = tmp()
        val v = File(d, "Fool Night.f1080p.mp4").apply { writeBytes(disguised(video)) }
        val a = File(d, "Fool Night.faac-English.mp4").apply { writeBytes(disguised(audio)) }
        val rv = HiddenMedia.clean(v)!!
        val ra = HiddenMedia.clean(a)!!
        assertEquals(3, rv.images); assertEquals(3L * 70, rv.removedBytes); assertEquals(0L, rv.dropped)
        assertEquals(3, ra.images)
        assertEquals(sha(video), sha(v))
        assertEquals(sha(audio), sha(a))
        // no temp file is left behind, and cleaning again does nothing
        assertEquals(setOf(v.name, a.name), d.list()!!.toSet())
        assertNull(HiddenMedia.clean(v))
    }

    @Test
    fun otherPictureTypesInFrontOfTsAreRemovedToo() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(300) { 0x11 } + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val gif = "GIF89a".toByteArray() + ByteArray(40) { 0x22 } + byteArrayOf(0x3B)
        for (prefix in listOf(jpeg, gif)) {
            val f = File(tmp(), "p.f720p.mp4").apply { writeBytes(disguised(video, prefix)) }
            val r = HiddenMedia.clean(f)!!
            assertEquals(3, r.images)
            assertEquals(sha(video), sha(f))
        }
    }

    @Test
    fun mp4PiecesBehindAPictureAreCleanedByBox() {
        fun box(type: String, payload: ByteArray): ByteArray {
            val o = ByteArrayOutputStream()
            val size = 8 + payload.size
            o.write(byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()))
            o.write(type.toByteArray()); o.write(payload)
            return o.toByteArray()
        }
        val init = box("ftyp", "isom0000".toByteArray()) + box("moov", ByteArray(60) { 3 })
        val seg1 = box("moof", ByteArray(30) { 4 }) + box("mdat", ByteArray(2000) { 5 })
        val seg2 = box("moof", ByteArray(30) { 6 }) + box("mdat", ByteArray(3000) { 7 })
        val clean = init + seg1 + seg2
        val f = File(tmp(), "m.f1080p.mp4").apply { writeBytes(png + init + png + seg1 + png + seg2) }
        assertEquals(HiddenMedia.Kind.MP4, HiddenMedia.kind(f))
        val r = HiddenMedia.clean(f)!!
        assertEquals(3, r.images)
        assertEquals(sha(clean), sha(f))
    }

    @Test
    fun anUnreadableTailNeverCorruptsThePart() {
        // picture + a stream that is neither TS nor MP4: left exactly as it was
        val f = File(tmp(), "x.f1.mp4").apply { writeBytes(png + ByteArray(4000) { 9 }) }
        val before = sha(f)
        assertNull(HiddenMedia.clean(f))
        assertEquals(before, sha(f))
    }

    @Test
    fun keptPartsOfOneTargetAreCleanedAndOtherFilesAreNot() {
        val d = tmp()
        val target = File(d, "Fool Night.mp4")
        val v = File(d, "Fool Night.f1080p.mp4").apply { writeBytes(disguised(video)) }
        val a = File(d, "Fool Night.faac-English.mp4").apply { writeBytes(disguised(audio)) }
        val partial = File(d, "Fool Night.f720p.mp4.part").apply { writeBytes(disguised(video)) }
        val other = File(d, "Other.f1080p.mp4").apply { writeBytes(disguised(video)) }
        val otherBefore = sha(other); val partialBefore = sha(partial)
        assertEquals(2, HiddenMedia.cleanKeptParts(target))
        assertEquals(sha(video), sha(v)); assertEquals(sha(audio), sha(a))
        assertEquals(otherBefore, sha(other)); assertEquals(partialBefore, sha(partial))
        assertEquals(0, HiddenMedia.cleanKeptParts(target))
    }

    @Test
    fun bigPartsAreStreamedAndStayExact() {
        // 40 pieces with the 70-byte picture, bigger than one read window of the cleaner
        val o = ByteArrayOutputStream(); val c = ByteArrayOutputStream()
        repeat(40) {
            val seg = ByteArray(188 * 1500)
            for (i in 0 until 1500) { seg[i * 188] = 0x47; for (j in 1 until 188) seg[i * 188 + j] = ((i * 31 + j + it) and 0x7F).toByte() }
            o.write(png); o.write(seg); c.write(seg)
        }
        val f = File(tmp(), "big.f1.mp4").apply { writeBytes(o.toByteArray()) }
        val r = HiddenMedia.clean(f)!!
        assertEquals(40, r.images); assertEquals(0L, r.dropped)
        assertEquals(sha(c.toByteArray()), sha(f))
    }

    // ---- with the real ffmpeg 7.1.x: the exact merge command yt-dlp runs ----

    private val ffmpeg = File("/usr/bin/ffmpeg")
    private fun merge(v: File, a: File, out: File): Pair<Int, String> {
        val cmd = listOf(
            ffmpeg.absolutePath, "-y", "-loglevel", "repeat+info", "-i", "file:${v.absolutePath}", "-i", "file:${a.absolutePath}",
            "-c", "copy", "-map", "0:v:0", "-map", "1:a:0", "-bsf:a:0", "aac_adtstoasc", "-movflags", "+faststart", "file:${out.absolutePath}",
        )
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val text = p.inputStream.readBytes().toString(Charsets.UTF_8)
        return p.waitFor() to text
    }

    @Test
    fun ffmpegMergeFailsOnDisguisedPartsAndWorksAfterCleaning() {
        assumeTrue(ffmpeg.exists())
        val d = tmp()
        val v = File(d, "Fool Night.f120p.mp4").apply { writeBytes(disguised(video)) }
        val a = File(d, "Fool Night.faac-English.mp4").apply { writeBytes(disguised(audio)) }
        val (badCode, badLog) = merge(v, a, File(d, "bad.temp.mp4"))
        assertNotEquals(0, badCode)
        assertTrue(badLog, badLog.contains("png_pipe"))
        assertTrue(badLog, badLog.contains("Stream map '' matches no streams"))
        assertTrue(badLog, badLog.contains("Error opening output files: Invalid argument"))

        assertEquals(2, HiddenMedia.cleanKeptParts(File(d, "Fool Night.mp4")))
        val out = File(d, "Fool Night.temp.mp4")
        val (code, log) = merge(v, a, out)
        assertEquals(log, 0, code)
        assertTrue(out.length() > 0)
        assertFalse(log, log.contains("png_pipe"))
        assertEquals(HiddenMedia.Kind.NONE, HiddenMedia.kind(v))
        assertEquals(MediaCheck.Kind.MP4, MediaCheck.inspect(out))
    }

    @Test
    fun normalPartsMergeUnchangedAndAreNotRewritten() {
        assumeTrue(ffmpeg.exists())
        val d = tmp()
        val v = File(d, "n.f120p.mp4").apply { writeBytes(video) }
        val a = File(d, "n.faac-English.mp4").apply { writeBytes(audio) }
        val before = sha(v) + sha(a)
        assertEquals(0, HiddenMedia.cleanKeptParts(File(d, "n.mp4")))
        assertEquals(before, sha(v) + sha(a))
        val (code, log) = merge(v, a, File(d, "n.temp.mp4"))
        assertEquals(log, 0, code)
    }
}
