package com.shekh.bddm.data

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Bug 156: some players (MegaPlay "HD-1" and similar) put a fake 1x1 picture in front of every
 * video/audio piece: [fake image][real MPEG-TS]. Browsers' players skip the picture; yt-dlp joins
 * the pieces as they are, so the kept part is PNG+TS+PNG+TS... and ffmpeg's merge probes it as
 * "png_pipe ... Video: png, rgba, 1x1", then "-map 1:a:0" matches no stream ("Invalid argument").
 * Port of the PC app's disguise.go (hiddenTS / imageMagic), but it removes the pictures from the
 * downloaded part instead of telling ffmpeg to read it as MPEG-TS, so the part becomes the exact
 * bytes the server's real pieces hold. Parts that do not start with a picture are never touched.
 */
object HiddenMedia {
    enum class Kind { NONE, TS, MP4 }

    class Result(val kind: Kind, val images: Int, val removedBytes: Long, val dropped: Long)

    private const val TS_PACKET = 188
    private const val PROBE = 64 * 1024
    private const val WINDOW = 1 shl 20
    private val PNG_SIG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private val BOX_TYPES = setOf("ftyp", "styp", "moof", "moov", "mdat", "sidx", "free", "skip", "emsg", "pssh", "prft")

    /** The data starts like a picture file (same list as the PC app). */
    fun imageMagic(b: ByteArray, off: Int = 0, len: Int = b.size - off): Boolean {
        fun starts(sig: ByteArray, from: Int = 0): Boolean {
            if (len - from < sig.size) return false
            for (i in sig.indices) if (b[off + from + i] != sig[i]) return false
            return true
        }
        return starts(PNG_SIG) ||
            starts(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())) ||
            starts("GIF8".toByteArray()) ||
            starts("BM".toByteArray()) ||
            (starts("RIFF".toByteArray()) && starts("WEBP".toByteArray(), 8))
    }

    private fun tsRun(b: ByteArray, i: Int, lim: Int): Boolean =
        i + 2 * TS_PACKET < lim && b[i] == 0x47.toByte() && b[i + TS_PACKET] == 0x47.toByte() && b[i + 2 * TS_PACKET] == 0x47.toByte()

    private fun boxAt(b: ByteArray, i: Int, lim: Int): Boolean {
        if (i + 8 > lim) return false
        val size = u32(b, i)
        val type = String(b, i + 4, 4, Charsets.ISO_8859_1)
        return type in BOX_TYPES && (size >= 8 || size == 1L || size == 0L)
    }

    private fun u32(b: ByteArray, i: Int): Long =
        ((b[i].toLong() and 0xFF) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or
            ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)

    private val MP4_START = setOf("ftyp", "styp", "moof", "moov")

    /** What follows a picture at the start of [head]: real MPEG-TS, a real MP4, or neither (then NONE). */
    fun kindOf(head: ByteArray, len: Int = head.size): Kind {
        if (!imageMagic(head, 0, len)) return Kind.NONE
        for (i in 4 until minOf(len, PROBE)) if (tsRun(head, i, len)) return Kind.TS
        val end = pngEnd(head, 0, len)
        if (end > 0 && boxAt(head, end, len) && String(head, end + 4, 4, Charsets.ISO_8859_1) in MP4_START) return Kind.MP4
        for (i in 4 until minOf(len - 8, PROBE)) {
            if (boxAt(head, i, len) && String(head, i + 4, 4, Charsets.ISO_8859_1) in MP4_START) return Kind.MP4
        }
        return Kind.NONE
    }

    /** True when [file] starts with a fake picture followed by real TS/MP4 data. */
    fun needsCleaning(file: File): Boolean = kind(file) != Kind.NONE

    fun kind(file: File): Kind {
        if (!file.isFile || file.length() < 16) return Kind.NONE
        val head = ByteArray(PROBE + 4 * TS_PACKET)
        val n = try { file.inputStream().use { readFully(it, head) } } catch (_: Exception) { 0 }
        return if (n <= 0) Kind.NONE else kindOf(head, n)
    }

    /** End offset of a well-formed PNG that starts at [off] (relative to [off] = 0), or -1. */
    fun pngEnd(b: ByteArray, off: Int, lim: Int): Int {
        if (lim - off < 8) return -1
        for (i in 0 until 8) if (b[off + i] != PNG_SIG[i]) return -1
        var p = off + 8
        var chunks = 0
        while (p + 12 <= lim && chunks < 64) {
            val len = u32(b, p)
            if (len > 1L shl 20) return -1
            val end = p + 12 + len.toInt()
            if (end > lim) return -1
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            if (!type.all { it in 'A'..'Z' || it in 'a'..'z' }) return -1
            if (type == "IEND") return end - off
            p = end
            chunks++
        }
        return -1
    }

    /**
     * Removes the fake pictures from [file] in place (written to a temp file next to it, then
     * swapped in, so a stop in the middle never leaves a half-cleaned part). Returns null when the
     * file is not a disguised part or the cleaning could not be done; the file is then untouched.
     */
    fun clean(file: File): Result? {
        val kind = kind(file)
        if (kind == Kind.NONE) return null
        val tmp = File(file.parentFile, ".bddm-clean-" + file.name.take(80))
        tmp.delete()
        val res = try {
            file.inputStream().buffered(WINDOW).use { ins ->
                tmp.outputStream().buffered(WINDOW).use { out ->
                    if (kind == Kind.TS) cleanTs(ins, out) else cleanMp4(ins, out)
                }
            }
        } catch (_: Throwable) { null }
        if (res == null || res.images == 0 || tmp.length() <= 0L) { tmp.delete(); return null }
        return if (swap(tmp, file)) res else { tmp.delete(); null }
    }

    private fun swap(tmp: File, dst: File): Boolean {
        if (tmp.renameTo(dst)) return true
        return try { dst.delete() && tmp.renameTo(dst) } catch (_: Exception) { false }
    }

    private class Window(val input: InputStream) {
        val buf = ByteArray(WINDOW + 4 * TS_PACKET)
        var pos = 0
        var lim = 0
        var eof = false
        val avail get() = lim - pos

        /** Makes at least [min] bytes available unless the file ended. */
        fun fill(min: Int) {
            if (avail >= min || eof) return
            if (pos > 0) { System.arraycopy(buf, pos, buf, 0, avail); lim -= pos; pos = 0 }
            while (lim < buf.size && lim < min + WINDOW / 2) {
                val n = input.read(buf, lim, buf.size - lim)
                if (n < 0) { eof = true; break }
                lim += n
            }
        }
    }

    private fun cleanTs(input: InputStream, out: OutputStream): Result {
        val w = Window(input)
        var images = 0
        var removed = 0L
        var dropped = 0L
        while (true) {
            w.fill(PROBE + 3 * TS_PACKET)
            if (w.avail == 0) break
            val b = w.buf
            // A run of whole, aligned TS packets is copied as it is. A packet is real when it starts
            // with 0x47 and the next thing is another packet, the next picture, or the end of the file.
            var p = w.pos
            while (p + TS_PACKET <= w.lim && b[p] == 0x47.toByte()) {
                val next = p + TS_PACKET
                val ok = if (next == w.lim) w.eof else (b[next] == 0x47.toByte() || imageMagic(b, next, w.lim - next))
                if (!ok) break
                p = next
            }
            if (p > w.pos) { out.write(b, w.pos, p - w.pos); w.pos = p; continue }
            if (imageMagic(b, w.pos, w.avail)) {
                var n = pngEnd(b, w.pos, w.lim)
                if (n < 0) {
                    n = -1
                    var i = w.pos + 4
                    val stop = minOf(w.lim, w.pos + PROBE + 3 * TS_PACKET)
                    while (i < stop) { if (tsRun(b, i, w.lim) || (w.eof && b[i] == 0x47.toByte() && w.lim - i >= TS_PACKET && (w.lim - i) % TS_PACKET == 0)) { n = i - w.pos; break }; i++ }
                    if (n < 0) n = 1 // not a recognisable picture: treated as noise below
                }
                if (n > 1) { images++; removed += n; w.pos += n; continue }
            }
            // Noise that is neither a packet nor a picture: skip one byte and look again (never copied).
            dropped++; w.pos++
        }
        return Result(Kind.TS, images, removed, dropped)
    }

    private fun cleanMp4(input: InputStream, out: OutputStream): Result {
        val w = Window(input)
        var images = 0
        var removed = 0L
        while (true) {
            w.fill(PROBE + 16)
            if (w.avail == 0) break
            val b = w.buf
            if (imageMagic(b, w.pos, w.avail)) {
                var n = pngEnd(b, w.pos, w.lim)
                if (n < 0) {
                    var i = w.pos + 4
                    val stop = minOf(w.lim - 8, w.pos + PROBE)
                    while (i < stop) { if (boxAt(b, i, w.lim) && String(b, i + 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "styp", "moof", "moov")) { n = i - w.pos; break }; i++ }
                }
                if (n <= 0) throw IllegalStateException("picture without end")
                images++; removed += n; w.pos += n
                continue
            }
            if (!boxAt(b, w.pos, w.lim)) throw IllegalStateException("not an MP4 box at the cleaned position")
            val size32 = u32(b, w.pos)
            var header = 8
            var size = size32
            if (size32 == 1L) {
                if (w.avail < 16) throw IllegalStateException("short box")
                size = (u32(b, w.pos + 8) shl 32) or u32(b, w.pos + 12); header = 16
            }
            // Copy the box (can be very big) in pieces; size 0 = to the end of the file.
            var left = if (size32 == 0L) Long.MAX_VALUE else size
            while (left > 0) {
                w.fill(1)
                if (w.avail == 0) break
                val take = minOf(left, w.avail.toLong()).toInt()
                out.write(w.buf, w.pos, take); w.pos += take; left -= take
            }
            if (header < 8) break
        }
        return Result(Kind.MP4, images, removed, 0)
    }

    /**
     * Cleans the parts yt-dlp kept for [target] (stem.f<id>.ext, never .part/.ytdl/.temp files).
     * Returns how many parts were changed. Used before a run (Retry on kept parts) and after a
     * failed merge, so the next run merges the clean parts without downloading again.
     */
    fun cleanKeptParts(target: File): Int {
        var changed = 0
        for (f in YtDlpErrors.leftoverParts(target)) {
            val n = f.name
            if (n.endsWith(".part") || n.endsWith(".ytdl") || n.contains(".temp.", true)) continue
            if (clean(f) != null) changed++
        }
        return changed
    }

    private fun readFully(i: InputStream, b: ByteArray): Int {
        var n = 0
        while (n < b.size) { val r = i.read(b, n, b.size - n); if (r < 0) break; n += r }
        return n
    }
}
