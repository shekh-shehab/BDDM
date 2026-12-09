package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64

/** Item 185: files a page builds inside itself (blob: / data: links) are saved with the right name. */
class Item185Test {

    @Test
    fun downloadAttributeNameWins() {
        assertEquals("frames_10.zip", BlobDownload.fileName("frames_10.zip", null, "application/zip"))
        assertEquals("my-frames.zip", BlobDownload.fileName("my-frames.zip", "attachment; filename=\"other.zip\"", "application/zip"))
    }

    @Test
    fun nameWithoutExtensionGetsOneFromTheMimeType() {
        assertEquals("frames.zip", BlobDownload.fileName("frames", null, "application/zip"))
        assertEquals("frames.pdf", BlobDownload.fileName("frames", null, "", "application/pdf"))
        assertEquals("photo.png", BlobDownload.fileName("photo", null, "image/png; charset=binary"))
    }

    @Test
    fun noNameUsesDispositionThenDownload() {
        assertEquals("report.csv", BlobDownload.fileName(null, "attachment; filename=\"report.csv\"", "text/csv"))
        assertEquals("r\u00e9sum\u00e9.pdf", BlobDownload.fileName("", "attachment; filename*=UTF-8''r%C3%A9sum%C3%A9.pdf", "application/pdf"))
        assertEquals("download.zip", BlobDownload.fileName(null, null, "application/x-zip-compressed"))
        assertEquals("download.bin", BlobDownload.fileName(null, null, ""))
        assertEquals("download.bin", BlobDownload.fileName("", "", "application/something-unknown"))
    }

    @Test
    fun octetStreamDoesNotAddBinToANamedFile() {
        assertEquals("data", BlobDownload.fileName("data", null, "application/octet-stream"))
        assertEquals("data.xyz", BlobDownload.fileName("data.xyz", null, "application/octet-stream"))
    }

    @Test
    fun unsafeCharactersAndFoldersAreRemoved() {
        assertEquals("evil.zip", BlobDownload.fileName("../../etc/evil.zip", null, "application/zip"))
        assertEquals("a_b_c.zip", BlobDownload.fileName("a:b*c.zip", null, "application/zip"))
        assertEquals("win.zip", BlobDownload.fileName("C:\\temp\\win.zip", null, "application/zip"))
        val long = "x".repeat(400) + ".zip"
        val out = BlobDownload.fileName(long, null, "application/zip")
        assertTrue(out.length <= 150)
        assertTrue(out.endsWith(".zip"))
    }

    @Test
    fun dataLinkName() {
        assertEquals("download.txt", BlobDownload.dataFileName(null, "text/plain"))
        assertEquals("notes.txt", BlobDownload.dataFileName("notes.txt", "text/plain"))
    }

    private fun tmp(): File = File.createTempFile("blobsink", ".tmp")

    @Test
    fun sinkWritesChunksInOrderToAFile() {
        val f = tmp()
        val sink = BlobSink(f)
        val a = ByteArray(1000) { (it % 251).toByte() }
        val b = ByteArray(777) { (it % 13).toByte() }
        sink.write(0, Base64.getEncoder().encodeToString(a))
        sink.write(1, Base64.getEncoder().encodeToString(b))
        sink.close()
        assertEquals(1777L, sink.bytes)
        assertArrayEquals(a + b, f.readBytes())
        f.delete()
    }

    @Test
    fun sinkRefusesAChunkOutOfOrder() {
        val f = tmp()
        val sink = BlobSink(f)
        sink.write(0, Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))
        try {
            sink.write(2, Base64.getEncoder().encodeToString(byteArrayOf(4)))
            fail("a skipped chunk must be refused")
        } catch (_: IOException) {}
        sink.discard()
        assertFalse(f.exists())
    }

    @Test
    fun sinkHandlesALargeFileInChunks() {
        val f = tmp()
        val sink = BlobSink(f)
        val chunk = ByteArray(786432) { (it % 255).toByte() }
        val enc = Base64.getEncoder().encodeToString(chunk)
        repeat(40) { sink.write(it, enc) } // 30 MB without ever holding it all
        sink.close()
        assertEquals(40L * chunk.size, sink.bytes)
        assertEquals(40L * chunk.size, f.length())
        f.delete()
    }

    @Test
    fun sinkRejectsBadBase64() {
        val f = tmp()
        val sink = BlobSink(f)
        try {
            sink.write(0, "***not base64***")
            fail("bad data must fail")
        } catch (_: IllegalArgumentException) {}
        sink.discard()
    }
}
