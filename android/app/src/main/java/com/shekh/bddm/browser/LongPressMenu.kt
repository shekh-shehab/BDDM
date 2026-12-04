package com.shekh.bddm.browser

import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * Items 171 / 172: pure logic for the long-press menu on images and links in the
 * browser (what was pressed, data: URL decoding, file names, header text).
 * Kept free of Android classes so it can be unit-tested on the JVM.
 */
object LongPressMenu {
    // Same values as WebView.HitTestResult.*
    const val IMAGE_TYPE = 5
    const val SRC_ANCHOR_TYPE = 7
    const val SRC_IMAGE_ANCHOR_TYPE = 8

    enum class Target { None, Image, Link, ImageLink }

    fun targetFor(hitType: Int): Target = when (hitType) {
        IMAGE_TYPE -> Target.Image
        SRC_ANCHOR_TYPE -> Target.Link
        SRC_IMAGE_ANCHOR_TYPE -> Target.ImageLink
        else -> Target.None
    }

    fun isHttp(url: String?) = url != null && (url.startsWith("http://", true) || url.startsWith("https://", true))
    fun isData(url: String?) = url != null && url.startsWith("data:", true)
    fun isBlob(url: String?) = url != null && url.startsWith("blob:", true)

    /**
     * Works out the image URL and the link URL from a hit.
     * [extra] is HitTestResult.extra, [hrefUrl] / [hrefSrc] are the "url" / "src" values from
     * requestFocusNodeHref, [imageRef] is the "url" value from requestImageRef.
     */
    fun resolve(target: Target, extra: String?, hrefUrl: String?, hrefSrc: String?, imageRef: String?): Pair<String?, String?> {
        val ex = extra?.trim()?.ifBlank { null }
        val hu = hrefUrl?.trim()?.ifBlank { null }
        val hs = hrefSrc?.trim()?.ifBlank { null }
        val ir = imageRef?.trim()?.ifBlank { null }
        return when (target) {
            Target.None -> null to null
            Target.Image -> (ex ?: ir ?: hs) to null
            Target.Link -> null to (ex ?: hu)
            Target.ImageLink -> {
                // extra is normally the image src. The anchor href comes from requestFocusNodeHref ("url").
                val src = hs ?: ir
                val image: String?
                val link: String?
                if (hu != null) {
                    link = hu
                    image = src ?: ex?.takeIf { it != hu }
                } else if (src != null) {
                    image = src
                    link = ex?.takeIf { it != src }
                } else {
                    image = ex
                    link = null
                }
                // An image inside a link to the same file: image options are enough.
                if (image != null && link != null && image == link) image to null else image to link
            }
        }
    }

    /** The MIME type written in a data: URL header ("data:image/webp;base64,..." -> "image/webp"). */
    fun dataUrlMime(url: String): String? {
        val s = url.trim()
        if (!s.startsWith("data:", true)) return null
        val header = s.substring(5).substringBefore(',')
        return header.split(';').map { it.trim().lowercase() }.firstOrNull { it.contains('/') }
    }

    class DataUrl(val mime: String, val bytes: ByteArray)

    /**
     * Parses "data:[<mediatype>][;param=value][;base64],<data>".
     * Returns null when it is not a data: URL or the payload cannot be decoded.
     */
    fun parseDataUrl(url: String): DataUrl? {
        val s = url.trim()
        if (!s.startsWith("data:", true)) return null
        val comma = s.indexOf(',')
        if (comma < 0) return null
        val meta = s.substring(5, comma)
        val payload = s.substring(comma + 1)
        val parts = meta.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val base64 = parts.any { it.equals("base64", true) }
        val mime = parts.firstOrNull { it.contains('/') }?.lowercase() ?: "text/plain"
        val bytes = try {
            if (base64) {
                val cleaned = percentDecodeToString(payload).filter { !it.isWhitespace() }
                Base64.getMimeDecoder().decode(cleaned)
            } else {
                percentDecode(payload)
            }
        } catch (_: Exception) {
            return null
        }
        return DataUrl(mime, bytes)
    }

    private fun hexVal(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** Percent-decodes to bytes. Unlike URLDecoder, '+' stays a plus sign. */
    fun percentDecode(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        val raw = StringBuilder()
        fun flushRaw() {
            if (raw.isNotEmpty()) { out.write(raw.toString().toByteArray(Charsets.UTF_8)); raw.setLength(0) }
        }
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hi = hexVal(s[i + 1]); val lo = hexVal(s[i + 2])
                if (hi >= 0 && lo >= 0) {
                    flushRaw()
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            raw.append(c)
            i++
        }
        flushRaw()
        return out.toByteArray()
    }

    private fun percentDecodeToString(s: String): String =
        if (s.contains('%')) String(percentDecode(s), Charsets.ISO_8859_1) else s

    private val MIME_EXT = mapOf(
        "image/jpeg" to "jpg", "image/jpg" to "jpg", "image/pjpeg" to "jpg",
        "image/png" to "png", "image/x-png" to "png", "image/apng" to "png",
        "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg",
        "image/bmp" to "bmp", "image/x-ms-bmp" to "bmp", "image/avif" to "avif",
        "image/heic" to "heic", "image/heif" to "heif", "image/tiff" to "tiff",
        "image/x-icon" to "ico", "image/vnd.microsoft.icon" to "ico",
        "application/pdf" to "pdf", "text/plain" to "txt", "text/html" to "html",
        "video/mp4" to "mp4", "video/webm" to "webm", "audio/mpeg" to "mp3",
    )
    private val KNOWN_EXT = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "svg", "bmp", "avif", "heic", "heif", "tif", "tiff", "ico",
        "pdf", "txt", "html", "htm", "zip", "rar", "7z", "mp4", "mkv", "webm", "mp3", "apk", "doc", "docx", "xls", "xlsx",
    )

    fun extensionForMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        MIME_EXT[m]?.let { return it }
        return null
    }

    private fun extOfName(name: String): String? {
        if (!name.contains('.')) return null
        val e = name.substringAfterLast('.').lowercase()
        return if (e in KNOWN_EXT) e else null
    }

    /** Last path segment of an http(s) URL, percent-decoded, or null. */
    fun nameFromUrl(url: String): String? {
        if (!isHttp(url)) return null
        val path = url.substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/')
        if (last.isBlank()) return null
        val decoded = String(percentDecode(last), Charsets.UTF_8)
        val clean = decoded.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim()
        return clean.ifBlank { null }
    }

    /**
     * A sensible file name for a downloaded image or link.
     * data: images become "image.<ext from MIME>"; http(s) URLs use their last path
     * segment when it has a known extension, otherwise "image.<ext>" / "download.<ext>".
     */
    fun suggestedFileName(url: String, mime: String? = null, image: Boolean = true): String {
        val fallbackBase = if (image) "image" else "download"
        if (isData(url)) {
            val parsed = parseDataUrl(url)
            val ext = extensionForMime(dataUrlMime(url)) ?: extensionForMime(mime) ?: if (image) "png" else "bin"
            return "$fallbackBase.$ext"
        }
        val fromUrl = nameFromUrl(url)
        if (fromUrl != null && extOfName(fromUrl) != null) return fromUrl
        val ext = extensionForMime(mime) ?: if (image) null else null
        if (fromUrl != null) {
            return if (ext != null) "$fromUrl.$ext" else fromUrl
        }
        return "$fallbackBase.${ext ?: if (image) "jpg" else "bin"}"
    }

    /** Short text for the menu header. */
    fun headerText(url: String, max: Int = 70): String {
        val u = url.trim()
        if (isData(u)) {
            val mime = u.substring(5).substringBefore(';').substringBefore(',').ifBlank { "" }
            return if (mime.isBlank()) "Embedded file (data)" else "Embedded $mime (data)"
        }
        val shown = u.removePrefix("https://").removePrefix("http://")
        if (shown.length <= max) return shown
        val head = shown.take(max * 2 / 3 - 1)
        val tail = shown.takeLast(max / 3 - 1)
        return "$head…$tail"
    }
}
