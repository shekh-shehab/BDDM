package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Item 220: TikTok original (1080p) quality from the "Download without watermark (HD)" link. */
class Item220Test {

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val size = body.size + 8
        out.write(byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()))
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        return out.toByteArray()
    }

    private fun tkhd(w: Int, h: Int): ByteArray {
        val b = ByteArray(84) // version 0 tkhd body
        fun put32(off: Int, v: Int) {
            b[off] = (v ushr 24).toByte(); b[off + 1] = (v ushr 16).toByte(); b[off + 2] = (v ushr 8).toByte(); b[off + 3] = v.toByte()
        }
        put32(76, w shl 16)
        put32(80, h shl 16)
        return box("tkhd", b)
    }

    private fun trak(handler: String, w: Int, h: Int) =
        box("trak", tkhd(w, h) + box("mdia", box("hdlr", ByteArray(8) + handler.toByteArray(Charsets.ISO_8859_1) + ByteArray(12))))

    private fun mp4(videoW: Int, videoH: Int, audio: Boolean): ByteArray {
        val moov = box("moov", (if (audio) trak("soun", 0, 0) else ByteArray(0)) + trak("vide", videoW, videoH))
        return box("ftyp", "isom".toByteArray() + ByteArray(8)) + moov + box("mdat", ByteArray(100))
    }

    private val hdHref = "/api-tik/download?token=atHsRx0cccHM6Ly92MTYudG9rY2RuLmNvbS9jZWMwODAwMTNlZWQwMzdkYTMxZDBiZjVlYTk3MGUyMy82YWU2ODEwMC83NzAzMTczODE1ODk0ODA1NzY3X29yaWdpbmFsLm1wNDE3OTg3Mzc2NjcO0O0O&amp;p=dtGslxrcdcG9raW8uY29tMTc5ODczNzY2NwO0O0OO0O0O"

    private fun responseHtml(): String = """<div class="tk-result">
        <a href="/api-tik/download?token=aaa&amp;p=bbb" class="btn">Download without watermark</a>
        <a href="$hdHref" class="btn">Download without watermark (HD)</a>
        <a href="/api-tik/download?token=ccc&amp;p=bbb">Download watermark</a>
        <a href="/api-tik/download?token=ddd&amp;p=bbb&amp;sf=.mp3">Download Mp3</a></div>"""

    @Test
    fun findsHdLinkAndMakesItAbsolute() {
        assertEquals(
            "https://tiktokio.com" + hdHref.replace("&amp;", "&"),
            TikTokOriginal.findHdLink(responseHtml())
        )
    }

    @Test
    fun noHdLinkWhenMissingOrForeign() {
        assertNull(TikTokOriginal.findHdLink("<a href=\"/api-tik/download?token=a\">Download without watermark</a>"))
        assertNull(TikTokOriginal.findHdLink("<a href=\"https://evil.example/api-tik/download?token=a\">Download without watermark (HD)</a>"))
        assertNull(TikTokOriginal.findHdLink(""))
        assertNull(TikTokOriginal.findHdLink("<div class=\"tk-error\">Invalid link</div>"))
    }

    @Test
    fun readsResolutionAndAudioFromMp4Header() {
        val info = TikTokOriginal.parseMp4(mp4(1080, 1440, audio = true))
        assertNotNull(info)
        assertEquals(1080, info!!.width)
        assertEquals(1440, info.height)
        assertTrue(info.hasAudio)
        assertFalse(TikTokOriginal.parseMp4(mp4(1080, 1440, audio = false))!!.hasAudio)
        assertNull(TikTokOriginal.parseMp4(ByteArray(20)))
        assertNull(TikTokOriginal.parseMp4(mp4(1080, 1440, true).copyOf(16)))
    }

    private fun info(vararg hs: Pair<Int, Int>): VideoInfo {
        return VideoInfo(
            url = "https://vt.tiktok.com/YSJa5gC4ye/", title = "t", site = "TikTok", duration = "0:13", thumb = "",
            formats = hs.map { VideoFormat("h:${it.first}", "${it.second}p", "", 0, "mp4", false) } + VideoFormat("audio:best", "Audio only (MP3)", "mp3", 0, "mp3", true),
            heights = hs.map { it.first to 1_000_000L },
            shortSides = hs.associate { it.first to it.second },
        )
    }

    private val orig = TikTokOriginal.Original("https://v16.tokcdn.com/x/y/7703173815894805767_original.mp4?dl=1", 1080, 1440, 6_048_145L, true)

    @Test
    fun addsOriginalAtTopWhenItIsHigherResolution() {
        val merged = TikTokOriginal.merge(info(960 to 720, 768 to 576), orig)
        val choices = LinkPaste.choices(merged)
        assertEquals(listOf("1080p", "720p", "576p", "Audio only (MP3)"), choices.map { it.title })
        assertEquals("h:1440", choices[0].id)
        assertEquals(6_048_145L, choices[0].size)
        assertTrue(choices[0].sizeText, choices[0].sizeText.startsWith("About 5."))
        assertEquals("h:960", choices[1].id)
        assertEquals("h:768", choices[2].id)
    }

    @Test
    fun doesNotAddOriginalWhenNotBetter() {
        val same = TikTokOriginal.merge(info(1440 to 1080, 960 to 720), orig)
        assertEquals(listOf(1440, 960), same.heights.map { it.first })
        val lower = TikTokOriginal.merge(info(1920 to 1080), orig.copy(width = 720, height = 1280))
        assertEquals(listOf(1920), lower.heights.map { it.first })
        assertEquals(info(960 to 720), TikTokOriginal.merge(info(960 to 720), null))
    }

    @Test
    fun addsOriginalWhenNothingElseIsListed() {
        val merged = TikTokOriginal.merge(info(), orig)
        assertEquals(listOf("1080p", "Audio only (MP3)"), LinkPaste.choices(merged).map { it.title })
    }

    @Test
    fun downloadPicksOriginalOnlyForItsOwnQualityOrBest() {
        val merged = TikTokOriginal.merge(info(960 to 720, 768 to 576), orig)
        assertTrue(TikTokOriginal.wantsOriginal("h:1440", orig, merged))
        assertFalse(TikTokOriginal.wantsOriginal("h:960", orig, merged))
        assertFalse(TikTokOriginal.wantsOriginal("h:768", orig, merged))
        assertTrue(TikTokOriginal.wantsOriginal("best", orig, merged))
        assertFalse(TikTokOriginal.wantsOriginal("audio:best", orig, merged))
        assertTrue(TikTokOriginal.wantsOriginal("ttorig:1440", orig, null))
        assertTrue(TikTokOriginal.wantsOriginal("h:1440", orig, null))
        assertFalse(TikTokOriginal.wantsOriginal("h:960", orig, null))
        val already = info(1440 to 1080, 960 to 720)
        assertFalse(TikTokOriginal.wantsOriginal("best", orig, already))
        assertFalse(TikTokOriginal.wantsOriginal("h:1440", orig, already))
    }
}
