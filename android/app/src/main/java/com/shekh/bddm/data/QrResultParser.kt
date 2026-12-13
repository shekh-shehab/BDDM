package com.shekh.bddm.data

/**
 * Item 196: decides what the browser does with the text read from a QR code.
 * Pure Kotlin so it is covered by unit tests.
 */
sealed class QrAction {
    /** A web address that is safe to load in the browser. */
    data class Open(val url: String) : QrAction()

    /**
     * Anything that is not a web address. [kind] is a short English label for the dialog title,
     * [copyValue] is what Copy puts on the clipboard (e.g. only the Wi-Fi password),
     * and [link] is a web address found inside the text, if any.
     */
    data class Text(
        val text: String,
        val kind: String = QrResultParser.KIND_TEXT,
        val copyValue: String = text,
        val link: String? = null,
    ) : QrAction()

    /** A link type that must never run from a QR code (javascript:, file:, ...). */
    data class Blocked(val text: String, val scheme: String) : QrAction()

    object Empty : QrAction()
}

object QrResultParser {
    const val KIND_TEXT = "Scanned text"
    const val KIND_WIFI = "Wi-Fi network"
    const val KIND_EMAIL = "Email"
    const val KIND_PHONE = "Phone number"
    const val KIND_SMS = "SMS"
    const val KIND_CONTACT = "Contact"
    const val KIND_LOCATION = "Location"
    const val KIND_MAGNET = "Magnet link"

    /** Schemes that could run code or read local data; never opened automatically. */
    val BLOCKED_SCHEMES = setOf(
        "javascript", "vbscript", "file", "data", "content", "intent", "about", "chrome", "blob", "jar",
    )

    private val schemeRe = Regex("""^([a-zA-Z][a-zA-Z0-9+.\-]*):""")
    private val webUrlRe = Regex("""^https?://[^\s/?#@]+(@[^\s/?#]+)?([/?#]\S*)?$""", RegexOption.IGNORE_CASE)
    private val bareDomainRe = Regex(
        """^(www\.)?([a-z0-9]([a-z0-9\-]*[a-z0-9])?\.)+[a-z]{2,63}(:\d{1,5})?([/?#]\S*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val ipv4Re = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(:\d{1,5})?([/?#]\S*)?$""")
    private val emailRe = Regex("""^[^\s@/]+@[^\s@/]+\.[a-z]{2,}$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String?): QrAction {
        val text = raw?.replace("\u0000", "")?.trim().orEmpty()
        if (text.isEmpty()) return QrAction.Empty

        // Remove invisible characters some generators add around links.
        val clean = text.trim('\uFEFF', '\u200B')
        val scheme = schemeRe.find(clean)?.groupValues?.get(1)?.lowercase()

        // Something like "  JavaScript:alert(1)" or "file:///sdcard/x".
        val compact = clean.filterNot { it.isWhitespace() || it.isISOControl() }
        val compactScheme = schemeRe.find(compact)?.groupValues?.get(1)?.lowercase()
        if (compactScheme != null && compactScheme in BLOCKED_SCHEMES) return QrAction.Blocked(clean, compactScheme)

        if (scheme == "http" || scheme == "https") {
            if (!clean.contains(Regex("""\s""")) && webUrlRe.matches(clean)) {
                return QrAction.Open(scheme + clean.substring(scheme.length))
            }
            return QrAction.Text(clean, link = extractUrl(clean))
        }

        if (scheme != null) {
            val rest = clean.substring(scheme.length + 1)
            when (scheme) {
                "wifi" -> return wifi(clean)
                "mailto" -> return QrAction.Text(clean, KIND_EMAIL, rest.substringBefore('?'))
                "matmsg" -> return QrAction.Text(clean, KIND_EMAIL, field(rest, "TO") ?: clean)
                "tel" -> return QrAction.Text(clean, KIND_PHONE, rest)
                "sms", "smsto", "mms", "mmsto" -> return QrAction.Text(clean, KIND_SMS, rest.substringBefore(':'))
                "geo" -> return QrAction.Text(clean, KIND_LOCATION, rest.substringBefore('?'))
                "mecard" -> return QrAction.Text(clean, KIND_CONTACT)
                "magnet" -> return QrAction.Text(clean, KIND_MAGNET)
            }
        }
        if (clean.startsWith("BEGIN:VCARD", ignoreCase = true)) return QrAction.Text(clean, KIND_CONTACT)

        if (!clean.contains(Regex("""\s"""))) {
            if (emailRe.matches(clean)) return QrAction.Text(clean, KIND_EMAIL)
            if (isBareWebAddress(clean)) return QrAction.Open("https://$clean")
        }
        return QrAction.Text(clean, link = extractUrl(clean))
    }

    /** "example.com", "www.example.com/path?q=1", "192.168.0.1:8080/x" (no scheme, no spaces). */
    fun isBareWebAddress(s: String): Boolean {
        if (s.contains('@')) return false
        if (bareDomainRe.matches(s)) {
            // "1.2.3" style numbers or file names like "photo.jpg" are not web addresses.
            val host = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
            val tld = host.substringAfterLast('.').lowercase()
            return tld.any { it.isLetter() } && tld !in FILE_EXTENSIONS
        }
        val ip = ipv4Re.matchEntire(s) ?: return false
        return (1..4).all { ip.groupValues[it].toInt() in 0..255 }
    }

    private val FILE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "gif", "txt", "pdf", "mp4", "mp3", "zip", "exe", "apk", "doc", "docx", "html", "htm",
    )

    private fun wifi(text: String): QrAction {
        val body = text.substringAfter(':')
        val ssid = field(body, "S")
        val pass = field(body, "P")
        val shown = buildString {
            append("Network: ").append(ssid ?: "(unknown)")
            val type = field(body, "T")
            if (!type.isNullOrBlank()) append("\nSecurity: ").append(type)
            if (!pass.isNullOrEmpty()) append("\nPassword: ").append(pass)
        }
        return QrAction.Text(shown, KIND_WIFI, pass?.takeIf { it.isNotEmpty() } ?: (ssid ?: text))
    }

    /** Reads KEY:value; from WIFI:/MATMSG: bodies, honouring backslash escapes. */
    internal fun field(body: String, key: String): String? {
        var i = 0
        while (i < body.length) {
            val start = i
            val sb = StringBuilder()
            while (i < body.length && body[i] != ';') {
                if (body[i] == '\\' && i + 1 < body.length) { sb.append(body[i + 1]); i += 2 } else { sb.append(body[i]); i++ }
            }
            i++ // skip ';'
            val part = sb.toString()
            val colon = part.indexOf(':')
            if (colon > 0 && part.substring(0, colon).equals(key, ignoreCase = true)) return part.substring(colon + 1)
            if (start == i) break
        }
        return null
    }
}
