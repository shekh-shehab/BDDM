package com.shekh.bddm.data

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Bug 152: checks what a finished video file really contains before it is marked Done.
 *
 * yt-dlp first writes an HLS stream as raw MPEG-TS into "name.mp4", then remuxes it into a
 * real MP4 (its FixupM3u8 step). If that run is stopped during the remux and is run again
 * with the same name, yt-dlp says "has already been downloaded" and exits OK without
 * remuxing, so a raw MPEG-TS file named .mp4 was marked Done. Browsers sniff it and play
 * it; MX Player and other strict players refuse it. Pure (java.io only) so it is unit tested.
 */
object MediaCheck {
    /**
     * [MP4_FRAGMENTED] (item 179) is a complete MP4 made of moof+mdat pieces, which is what yt-dlp
     * writes for an HLS stream whose segments are fMP4/CMAF and that has a single format (no merge,
     * and its FixupM3u8 step only handles MPEG-TS). It has no sample index, so MX Player and the
     * phone gallery cannot seek in it and jump back to the start.
     */
    enum class Kind { MISSING, EMPTY, MP4, MP4_FRAGMENTED, MP4_BROKEN, MPEG_TS, OTHER }

    private const val TS_PACKET = 188

    fun inspect(f: File): Kind {
        if (!f.isFile) return Kind.MISSING
        val len = f.length()
        if (len <= 0L) return Kind.EMPTY
        return try {
            RandomAccessFile(f, "r").use { raf ->
                val head = ByteArray(minOf(len, 4L * TS_PACKET).toInt())
                raf.readFully(head)
                when {
                    isMpegTs(head, len) -> Kind.MPEG_TS
                    isIsoBmff(head) -> when (mp4Layout(raf, len)) {
                        Layout.COMPLETE -> Kind.MP4
                        Layout.FRAGMENTED -> Kind.MP4_FRAGMENTED
                        Layout.BROKEN -> Kind.MP4_BROKEN
                    }
                    else -> Kind.OTHER
                }
            }
        } catch (_: IOException) { Kind.MISSING }
    }

    /** MPEG-TS: 0x47 sync byte at the start of every 188-byte packet. */
    fun isMpegTs(head: ByteArray, len: Long): Boolean {
        if (head.isEmpty() || head[0] != 0x47.toByte()) return false
        val packets = minOf(head.size / TS_PACKET, 4)
        if (packets == 0) return false
        if (packets == 1 && len > TS_PACKET) return false
        return (0 until packets).all { head[it * TS_PACKET] == 0x47.toByte() }
    }

    /** ISO base media (MP4/M4A/MOV): an "ftyp" (or "moov"/"free"/"mdat") box at offset 0. */
    fun isIsoBmff(head: ByteArray): Boolean {
        if (head.size < 8) return false
        val type = String(head, 4, 4, Charsets.ISO_8859_1)
        return type == "ftyp" || type == "moov" || type == "mdat" || type == "free" || type == "wide"
    }

    /**
     * Walks the top-level boxes: they must tile the file exactly and include both a
     * "moov" (the index players need) and an "mdat" (the media). A file cut off while it
     * was written fails one of these.
     */
    fun mp4Complete(raf: RandomAccessFile, len: Long): Boolean = mp4Layout(raf, len) != Layout.BROKEN

    enum class Layout { COMPLETE, FRAGMENTED, BROKEN }

    /** Like [mp4Complete], and tells a normal MP4 (index in "moov") from a fragmented one ("moof" boxes). */
    fun mp4Layout(raf: RandomAccessFile, len: Long): Layout {
        var pos = 0L
        var moov = false
        var mdat = false
        var moof = false
        val hdr = ByteArray(16)
        var boxes = 0
        while (pos < len) {
            if (++boxes > 100_000) return Layout.BROKEN
            if (len - pos < 8) return Layout.BROKEN
            raf.seek(pos)
            raf.readFully(hdr, 0, 8)
            var size = u32(hdr, 0)
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            var headerLen = 8L
            if (size == 1L) {
                if (len - pos < 16) return Layout.BROKEN
                raf.readFully(hdr, 8, 8)
                size = (u32(hdr, 8) shl 32) or u32(hdr, 12)
                headerLen = 16L
            } else if (size == 0L) {
                size = len - pos // box runs to the end of the file
            }
            if (size < headerLen || pos + size > len) return Layout.BROKEN
            if (type == "moov") moov = true
            if (type == "mdat") mdat = true
            if (type == "moof") moof = true
            pos += size
        }
        return if (!(moov && mdat)) Layout.BROKEN else if (moof) Layout.FRAGMENTED else Layout.COMPLETE
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or
            ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    /** Extensions whose files must be a real MP4 container. */
    fun wantsMp4(f: File): Boolean = f.extension.lowercase() in setOf("mp4", "m4a", "m4v", "mov")
}

/**
 * Bug 152: what to do with a video file before a (re)try and after yt-dlp returns.
 * [remux] turns MPEG-TS into MP4 (ffmpeg -c copy) and returns true on success.
 */
object VideoFinalizer {
    class NotFinishedException(msg: String) : IOException(msg)

    const val NOT_FINISHED = "The video file was not finished. Tap Retry to download it again."

    /** ffmpeg arguments to copy MPEG-TS streams into an MP4 file, like yt-dlp's FixupM3u8. */
    fun remuxArgs(src: File, dst: File): List<String> = listOf(
        "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
        "-i", src.absolutePath,
        "-c", "copy", "-bsf:a", "aac_adtstoasc",
        "-movflags", "+faststart",
        "-f", "mp4", dst.absolutePath,
    )

    /**
     * Item 179: ffmpeg arguments that rewrite a fragmented MP4 (moof+mdat) as a normal MP4 with the
     * index (moov, with the keyframe table) at the front. Streams are copied, nothing is re-encoded.
     * No aac_adtstoasc here: the audio already comes from MP4 and is not ADTS.
     */
    fun defragArgs(src: File, dst: File): List<String> = listOf(
        "-y", "-hide_banner", "-nostdin", "-loglevel", "error",
        "-i", src.absolutePath,
        "-map", "0", "-dn", "-ignore_unknown",
        "-c", "copy",
        "-movflags", "+faststart",
        "-f", "mp4", dst.absolutePath,
    )

    /** The right ffmpeg arguments for [src]: fragmented MP4 is rewritten, MPEG-TS is remuxed (item 179). */
    fun remuxArgsFor(src: File, dst: File): List<String> =
        if (MediaCheck.inspect(src) == MediaCheck.Kind.MP4_FRAGMENTED) defragArgs(src, dst) else remuxArgs(src, dst)

    /** Temp output beside the file, so the swap is a rename on the same storage. */
    fun tempFor(f: File): File = File(f.parentFile, ".bddm-remux-" + f.nameWithoutExtension.take(60) + ".mp4")

    /**
     * Before an attempt: a leftover target from an earlier attempt of this job must never
     * be picked up by yt-dlp's "has already been downloaded" shortcut unless it is a
     * real, complete MP4. Raw MPEG-TS is remuxed; anything broken is deleted so yt-dlp
     * downloads it again (and runs its own remux).
     */
    fun prepareTarget(target: File, remux: (File, File) -> Boolean) {
        if (!target.exists() || !MediaCheck.wantsMp4(target)) return
        when (MediaCheck.inspect(target)) {
            MediaCheck.Kind.MP4, MediaCheck.Kind.MP4_FRAGMENTED, MediaCheck.Kind.MISSING -> {}
            MediaCheck.Kind.MPEG_TS -> if (!tryRemux(target, remux)) target.delete()
            else -> target.delete()
        }
    }

    /**
     * After yt-dlp returns: the file is only Done when it is non-empty and, for MP4
     * names, a complete MP4 container. Raw MPEG-TS is remuxed first. Throws
     * [NotFinishedException] otherwise (the bad file is removed so a retry starts clean).
     */
    fun finish(file: File, remux: (File, File) -> Boolean): File {
        if (!file.isFile || file.length() <= 0L) throw NotFinishedException(NOT_FINISHED)
        if (!MediaCheck.wantsMp4(file)) return file
        when (MediaCheck.inspect(file)) {
            MediaCheck.Kind.MP4 -> return file
            // Item 179: a fragmented MP4 plays but cannot be seeked. Rewrite it with a real index;
            // if that fails the original is kept, because it still plays from the start.
            MediaCheck.Kind.MP4_FRAGMENTED -> { tryRemux(file, remux); return file }
            MediaCheck.Kind.MPEG_TS -> {
                if (tryRemux(file, remux)) return file
                file.delete()
                throw NotFinishedException(NOT_FINISHED)
            }
            MediaCheck.Kind.OTHER -> return file // e.g. a WebM a site served under an mp4 name; players sniff it
            else -> {
                file.delete()
                throw NotFinishedException(NOT_FINISHED)
            }
        }
    }

    private fun tryRemux(file: File, remux: (File, File) -> Boolean): Boolean {
        val tmp = tempFor(file)
        tmp.delete()
        val ok = try { remux(file, tmp) } catch (_: Throwable) { false }
        if (!ok || MediaCheck.inspect(tmp) != MediaCheck.Kind.MP4) {
            tmp.delete()
            return false
        }
        // rename(2) replaces the old file in one step, so the original is never lost.
        if (!tmp.renameTo(file)) {
            tmp.delete()
            return false
        }
        return true
    }
}
