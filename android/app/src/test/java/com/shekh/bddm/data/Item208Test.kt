package com.shekh.bddm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder

/** Item 208: Telegram Web stream links on Android. */
class Item208Test {
    private val meta = """{"dcId":5,"location":{"_":"inputDocumentFileLocation","id":"6289457560307114078","access_hash":"1331171242454721451","file_reference":[5,0,0,0,221]},"size":151900402,"mimeType":"video/mp4","fileName":"class 5"}"""
    private val webk = "https://web.telegram.org/k/stream/" + URLEncoder.encode(meta, "UTF-8").replace("+", "%20")

    @Test
    fun detectsTelegramStreamUrls() {
        assertTrue(TelegramStream.isStreamUrl(webk))
        assertTrue(TelegramStream.isStreamUrl("https://web.telegram.org/k/stream/{\"dcId\":2}"))
        assertTrue(TelegramStream.isStreamUrl("https://webk.telegram.org/stream/%7B%7D"))
        assertTrue(TelegramStream.isStreamUrl("https://weba.telegram.org/a/progressive/document123"))
        assertTrue(TelegramStream.isStreamUrl("https://webz.telegram.org/z/progressive/document123?fileName=a.mp4"))
        assertTrue(TelegramStream.isStreamUrl("https://web.telegram.org/progressive/document9"))
        assertTrue(TelegramStream.isStreamUrl("HTTPS://WEB.TELEGRAM.ORG/k/stream/x"))
        assertFalse(TelegramStream.isStreamUrl("https://web.telegram.org/k/"))
        assertFalse(TelegramStream.isStreamUrl("https://web.telegram.org/a/"))
        assertFalse(TelegramStream.isStreamUrl("https://example.com/k/stream/x"))
        assertFalse(TelegramStream.isStreamUrl("https://web.telegram.org.evil.com/k/stream/x"))
        assertFalse(TelegramStream.isStreamUrl("blob:https://web.telegram.org/abc"))
        assertFalse(TelegramStream.isStreamUrl(null))
    }

    @Test
    fun parsesFileNameSizeAndTypeFromTheLink() {
        val m = TelegramStream.parse(webk)!!
        assertEquals("class 5.mp4", m.fileName)
        assertEquals("class 5", m.rawFileName)
        assertEquals(151900402L, m.size)
        assertEquals("video/mp4", m.mimeType)
        assertEquals("6289457560307114078", m.docId)
        assertEquals("webk", m.variant)

        val raw = TelegramStream.parse("https://web.telegram.org/k/stream/" + meta)!!
        assertEquals("class 5.mp4", raw.fileName)

        val noName = TelegramStream.parse("https://web.telegram.org/k/stream/" + URLEncoder.encode("""{"dcId":2,"location":{"id":"777"},"size":10,"mimeType":"video/webm"}""", "UTF-8").replace("+", "%20"))!!
        assertEquals("telegram_777.webm", noName.fileName)
        assertEquals("", noName.rawFileName)

        val prog = TelegramStream.parse("https://web.telegram.org/a/progressive/document555?fileName=movie.mp4&size=42&mimeType=video%2Fmp4")!!
        assertEquals("movie.mp4", prog.fileName)
        assertEquals(42L, prog.size)
        assertEquals("weba", prog.variant)

        assertNull(TelegramStream.parse("https://example.com/video.mp4"))
    }

    @Test
    fun sanitizesNames() {
        assertEquals("a_b_c.mp4", TelegramStream.sanitizeFileName("a/b:c", "video/mp4"))
        assertEquals("clip.mkv", TelegramStream.sanitizeFileName("clip.mkv", "video/mp4"))
        assertEquals("telegram_video.mp4", TelegramStream.sanitizeFileName("  ", "video/mp4"))
        assertEquals("song.mp3", TelegramStream.sanitizeFileName("song", "audio/mpeg"))
    }

    @Test
    fun choosesTheSavedName() {
        val m = TelegramStream.parse(webk)
        // Name stored in the link wins over the sheet's automatic name (as on PC).
        assertEquals("class 5.mp4", TelegramStream.chooseName(m, "", "Telegram Web 590p.mp4"))
        // A name the user typed wins.
        assertEquals("My video.mp4", TelegramStream.chooseName(m, "My video", "Telegram Web 590p.mp4"))
        // No name in the link: keep the sheet's name with its quality suffix.
        val noName = TelegramStream.parse("https://web.telegram.org/k/stream/" + URLEncoder.encode("""{"dcId":2,"size":10}""", "UTF-8").replace("+", "%20"))
        assertEquals("Telegram Web 590p.mp4", TelegramStream.chooseName(noName, "", "Telegram Web 590p.mp4"))
        // A pasted link whose "name" is the link itself falls back to a Telegram name.
        assertEquals("telegram_video.mp4", TelegramStream.chooseName(noName, "", noName!!.url))
    }

    @Test
    fun parsesContentRange() {
        val cr = TelegramStream.parseContentRange("bytes 0-524287/151900402")!!
        assertEquals(0L, cr.start)
        assertEquals(524287L, cr.end)
        assertEquals(151900402L, cr.total)
        assertEquals(99L, TelegramStream.parseContentRange("bytes */99")!!.total)
        assertNull(TelegramStream.parseContentRange(""))
    }

    @Test
    fun checksAnswersAndRejectsRedirects() {
        val ok = TelegramStream.checkAnswer(206, false, "bytes 0-99/250", "video/mp4", 0, 100, 0) as TelegramStream.Step.Write
        assertEquals(0, ok.skip); assertEquals(100, ok.keep); assertEquals(250L, ok.total)
        // Overlapping answer: skip the bytes already saved.
        val overlap = TelegramStream.checkAnswer(206, false, "bytes 50-199/250", "video/mp4", 100, 150, 0) as TelegramStream.Step.Write
        assertEquals(50, overlap.skip); assertEquals(100, overlap.keep)
        // Redirects (no Service Worker) are errors, never saved.
        assertTrue(TelegramStream.checkAnswer(200, true, "", "text/html", 0, 500, 0) is TelegramStream.Step.Fail)
        assertTrue(TelegramStream.checkAnswer(302, false, "", "", 0, 0, 0) is TelegramStream.Step.Fail)
        assertTrue(TelegramStream.checkAnswer(206, false, "bytes 0-9/10", "text/html; charset=utf-8", 0, 10, 0) is TelegramStream.Step.Fail)
        assertTrue(TelegramStream.checkAnswer(404, false, "", "", 0, 0, 0) is TelegramStream.Step.Fail)
        assertTrue(TelegramStream.checkAnswer(416, false, "bytes */250", "", 250, 0, 0) is TelegramStream.Step.End)
        assertTrue(TelegramStream.checkAnswer(416, false, "bytes */250", "", 10, 0, 0) is TelegramStream.Step.Fail)
        val msg = (TelegramStream.checkAnswer(302, false, "", "", 0, 0, 0) as TelegramStream.Step.Fail).message
        assertTrue(msg.contains("HTTP 302"))
    }

    /** Chunk assembly: answers are appended at their offsets into a partial file, also across a pause/resume. */
    @Test
    fun assemblesChunksOnDisk() {
        val size = 2_500_000
        val src = ByteArray(size) { ((it * 31 + (it shr 8) * 17) and 0xff).toByte() }
        val f = File.createTempFile("tg208", ".part")
        try {
            fun append(raf: RandomAccessFile, offset: Int, status: Int, cr: String, body: ByteArray): Int {
                val step = TelegramStream.checkAnswer(status, false, cr, "video/mp4", offset.toLong(), body.size, 0) as TelegramStream.Step.Write
                raf.seek(offset.toLong())
                raf.write(body, step.skip, step.keep)
                return offset + step.keep
            }
            var off = 0
            RandomAccessFile(f, "rw").use { raf ->
                // Service Worker answers at most 512 KiB per request.
                while (off < 1_000_000) {
                    val end = minOf(off + 512 * 1024, size) - 1
                    off = append(raf, off, 206, "bytes $off-$end/$size", src.copyOfRange(off, end + 1))
                }
            }
            val paused = off
            // Resume: continue from the saved length.
            RandomAccessFile(f, "rw").use { raf ->
                var o = raf.length().toInt()
                assertEquals(paused, o)
                while (o < size) {
                    val end = minOf(o + 512 * 1024, size) - 1
                    o = append(raf, o, 206, "bytes $o-$end/$size", src.copyOfRange(o, end + 1))
                }
            }
            assertEquals(size.toLong(), f.length())
            assertTrue(src.contentEquals(f.readBytes()))
        } finally {
            f.delete()
        }
    }
}
