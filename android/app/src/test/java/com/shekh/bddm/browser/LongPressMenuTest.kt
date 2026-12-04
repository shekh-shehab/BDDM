package com.shekh.bddm.browser

import org.junit.Assert.*
import org.junit.Test

/** Items 171 / 172: long-press target, data: URL parsing, file names, header text. */
class LongPressMenuTest {

    private val png1x1 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    @Test
    fun hitTypes() {
        assertEquals(LongPressMenu.Target.Image, LongPressMenu.targetFor(5))
        assertEquals(LongPressMenu.Target.Link, LongPressMenu.targetFor(7))
        assertEquals(LongPressMenu.Target.ImageLink, LongPressMenu.targetFor(8))
        assertEquals(LongPressMenu.Target.None, LongPressMenu.targetFor(0))
        assertEquals(LongPressMenu.Target.None, LongPressMenu.targetFor(9))
    }

    @Test
    fun imageInsideLinkUsesImageSrcAndAnchorHref() {
        val (img, link) = LongPressMenu.resolve(
            LongPressMenu.Target.ImageLink,
            extra = "https://img.example/thumb.jpg",
            hrefUrl = "https://example.com/page",
            hrefSrc = "https://img.example/thumb.jpg",
            imageRef = null,
        )
        assertEquals("https://img.example/thumb.jpg", img)
        assertEquals("https://example.com/page", link)
    }

    @Test
    fun imageInsideLinkFallsBackToImageRef() {
        val (img, link) = LongPressMenu.resolve(
            LongPressMenu.Target.ImageLink,
            extra = null,
            hrefUrl = "https://example.com/page",
            hrefSrc = null,
            imageRef = "data:image/jpeg;base64,AAAA",
        )
        assertEquals("data:image/jpeg;base64,AAAA", img)
        assertEquals("https://example.com/page", link)
    }

    @Test
    fun imageInsideLinkExtraIsAnchorWhenSrcDiffers() {
        val (img, link) = LongPressMenu.resolve(
            LongPressMenu.Target.ImageLink,
            extra = "https://example.com/page",
            hrefUrl = null,
            hrefSrc = "https://img.example/thumb.jpg",
            imageRef = null,
        )
        assertEquals("https://img.example/thumb.jpg", img)
        assertEquals("https://example.com/page", link)
    }

    @Test
    fun imageLinkedToItselfShowsImageOnly() {
        val (img, link) = LongPressMenu.resolve(
            LongPressMenu.Target.ImageLink,
            extra = "https://img.example/a.png",
            hrefUrl = "https://img.example/a.png",
            hrefSrc = "https://img.example/a.png",
            imageRef = null,
        )
        assertEquals("https://img.example/a.png", img)
        assertNull(link)
    }

    @Test
    fun plainImageAndPlainLink() {
        assertEquals("https://a/b.png" to null, LongPressMenu.resolve(LongPressMenu.Target.Image, "https://a/b.png", null, null, null))
        assertEquals(null to "https://a/page", LongPressMenu.resolve(LongPressMenu.Target.Link, "https://a/page", null, null, null))
    }

    @Test
    fun parseBase64Png() {
        val d = LongPressMenu.parseDataUrl("data:image/png;base64,$png1x1")!!
        assertEquals("image/png", d.mime)
        assertEquals(0x89.toByte(), d.bytes[0])
        assertEquals('P'.code.toByte(), d.bytes[1])
        assertEquals('N'.code.toByte(), d.bytes[2])
        assertEquals('G'.code.toByte(), d.bytes[3])
    }

    @Test
    fun parseWithCharsetAndWhitespaceAndPercentEscapes() {
        val d = LongPressMenu.parseDataUrl("data:image/png;charset=utf-8;base64,iVBORw0KGgo%3D")!!
        assertEquals("image/png", d.mime)
        assertArrayEquals(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a), d.bytes)
        val w = LongPressMenu.parseDataUrl("data:image/gif;base64,R0lGO\nDlh")!!
        assertEquals("GIF89a", String(w.bytes))
    }

    @Test
    fun parsePlainTextDataUrlKeepsPlus() {
        val d = LongPressMenu.parseDataUrl("data:text/plain,a+b%20c")!!
        assertEquals("text/plain", d.mime)
        assertEquals("a+b c", String(d.bytes))
    }

    @Test
    fun parseSvgUtf8() {
        val d = LongPressMenu.parseDataUrl("data:image/svg+xml;utf8,<svg xmlns='http://www.w3.org/2000/svg'/>")!!
        assertEquals("image/svg+xml", d.mime)
        assertTrue(String(d.bytes).startsWith("<svg"))
    }

    @Test
    fun parseInvalid() {
        assertNull(LongPressMenu.parseDataUrl("https://example.com/a.png"))
        assertNull(LongPressMenu.parseDataUrl("data:image/png;base64"))
        val bad = LongPressMenu.parseDataUrl("data:image/png;base64,!!!!")
        assertTrue(bad == null || bad.bytes.isEmpty())
        assertEquals("image/webp", LongPressMenu.dataUrlMime("data:image/webp;base64,UklGR"))
    }

    @Test
    fun extensionFromMime() {
        assertEquals("jpg", LongPressMenu.extensionForMime("image/jpeg"))
        assertEquals("png", LongPressMenu.extensionForMime("IMAGE/PNG"))
        assertEquals("webp", LongPressMenu.extensionForMime("image/webp; charset=binary"))
        assertEquals("svg", LongPressMenu.extensionForMime("image/svg+xml"))
        assertNull(LongPressMenu.extensionForMime(null))
    }

    @Test
    fun fileNames() {
        assertEquals("image.png", LongPressMenu.suggestedFileName("data:image/png;base64,$png1x1", null, image = true))
        assertEquals("image.jpg", LongPressMenu.suggestedFileName("data:image/jpeg;base64,/9j/", null, image = true))
        assertEquals("image.webp", LongPressMenu.suggestedFileName("data:image/webp;base64,UklGR", null, image = true))
        assertEquals("photo.jpg", LongPressMenu.suggestedFileName("https://cdn.example.com/pics/photo.jpg?w=200", null, image = true))
        assertEquals("my file.png", LongPressMenu.suggestedFileName("https://cdn.example.com/my%20file.png", null, image = true))
        assertEquals("report.pdf", LongPressMenu.suggestedFileName("https://example.com/files/report.pdf", null, image = false))
    }

    @Test
    fun headerText() {
        assertEquals("example.com/a/b", LongPressMenu.headerText("https://example.com/a/b"))
        assertEquals("Embedded image/jpeg (data)", LongPressMenu.headerText("data:image/jpeg;base64,/9j/4AAQ"))
        val long = "https://example.com/" + "x".repeat(200) + "/end.jpg"
        val h = LongPressMenu.headerText(long)
        assertTrue(h.length <= 70)
        assertTrue(h.contains("…"))
        assertTrue(h.endsWith("end.jpg"))
    }
}
