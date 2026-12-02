package com.shekh.bddm.data

/**
 * Item 121 / 138: when an external browser shares a link or hands a download to
 * BDDM, decide whether to show the confirm popup, open the in-app browser, or
 * ignore the intent. The popup must be the sole task brought forward.
 */
object HandoffPolicy {
    const val ACTION_SEND = "android.intent.action.SEND"
    const val ACTION_SEND_MULTIPLE = "android.intent.action.SEND_MULTIPLE"
    const val ACTION_VIEW = "android.intent.action.VIEW"
    const val ACTION_DOWNLOAD = "android.intent.action.DOWNLOAD"

    private val BROWSE_MIME = setOf(
        "text/html",
        "application/xhtml+xml",
        "application/vnd.wap.xhtml+xml",
    )

    enum class Route { Popup, Browser, None }

    data class Parsed(
        val url: String,
        val fileName: String,
        val size: Long,
        val referer: String,
        val headers: Map<String, String>,
        val kind: PendingDownload.Kind,
    )

    fun isHandoffAction(action: String?): Boolean {
        val a = action ?: return false
        return a == ACTION_SEND || a == ACTION_SEND_MULTIPLE || a == ACTION_VIEW || a == ACTION_DOWNLOAD
    }

    fun isBrowseMime(mime: String?): Boolean {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        return m in BROWSE_MIME
    }

    fun isDownloadMime(mime: String?): Boolean {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        if (m.isEmpty() || m == "*/*") return false
        if (isBrowseMime(m)) return false
        return m.startsWith("video/") ||
            m.startsWith("audio/") ||
            m.startsWith("image/") ||
            m.startsWith("application/") ||
            m.startsWith("font/") ||
            m.startsWith("model/") ||
            m.startsWith("multipart/") ||
            m == "text/plain" ||
            m == "text/csv"
    }

    /**
     * Where an incoming intent should go. Popup never starts the main activity
     * or the in-app browser. Browser is only for an explicit "open this page
     * in BDDM" (or a search), not for a download handoff.
     */
    fun route(
        action: String?,
        url: String?,
        mime: String?,
        isInternalLaunch: Boolean = false,
        extras: Map<String, String> = emptyMap(),
        categories: Set<String> = emptySet(),
        scheme: String? = null,
        extraText: String? = null,
    ): Route {
        if (isInternalLaunch) return Route.Browser
        if (action == "android.intent.action.WEB_SEARCH") return Route.Browser
        if (action == "android.intent.action.MAIN" &&
            categories.any { it.equals("android.intent.category.APP_BROWSER", true) } &&
            !hasHandoffPayload(url, extraText, extras, scheme)
        ) return Route.Browser

        val resolved = urlFrom(action, url, extraText ?: extras["android.intent.extra.TEXT"], extras)
        val sch = (scheme ?: schemeOf(url) ?: schemeOf(resolved)).orEmpty().lowercase()
        val payload = hasHandoffPayload(url, extraText, extras, scheme) ||
            !resolved.isNullOrBlank() || sch == "file" || sch == "content"

        // Vivaldi/Kiwi (and some other Chromium forks) save the chosen app's
        // component and later start it with setClassName. That component is
        // often the LAUNCHER activity. They still put the file URL in data
        // and EXTRA_TEXT. getLaunchIntentForPackage() plus setData is the
        // same shape: ACTION_MAIN + a URL. A plain home-screen tap has no URL.
        if (action == ACTION_SEND || action == ACTION_SEND_MULTIPLE || action == ACTION_DOWNLOAD) {
            return if (payload) Route.Popup else Route.None
        }
        if (action == ACTION_VIEW) {
            if (sch == "magnet" || resolved?.startsWith("magnet:", true) == true) return Route.None
            if (sch == "file" || sch == "content") return Route.Popup
            if (hasDownloadSignals(mime, resolved, extras)) return Route.Popup
            // Item 150 / bug 138: Vivaldi / Kiwi's "External download manager" always repeats the link in
            // EXTRA_TEXT (plus filename extras). A link opened from Messenger / WhatsApp as the default
            // browser carries only the data URI. So VIEW + EXTRA_TEXT is a download handoff even when the
            // URL has no extension, and a data-only http(s) VIEW is a page to open in the browser.
            if (hasDownloaderMarkers(extraText, extras)) return Route.Popup
            return if (resolved.isNullOrBlank()) Route.None else Route.Browser
        }
        if (payload) return Route.Popup
        return Route.None
    }

    /** True when the intent carries a link or file the user asked BDDM to download. */
    fun hasHandoffPayload(
        url: String?,
        extraText: String? = null,
        extras: Map<String, String> = emptyMap(),
        scheme: String? = null,
    ): Boolean {
        if (!urlFrom(null, url, extraText ?: extras["android.intent.extra.TEXT"], extras).isNullOrBlank()) return true
        val sch = (scheme ?: schemeOf(url)).orEmpty().lowercase()
        if (sch == "file" || sch == "content") return true
        if (!extra(extras, "com.android.extra.filename", "filename", "title").isNullOrBlank()) return true
        if (!extra(extras, "content-disposition", "Content-Disposition").isNullOrBlank()) return true
        if (parseSize(extra(extras, "content-length", "Content-Length", "size")) > 0) return true
        return false
    }

    fun isPlainLauncherTap(
        action: String?,
        url: String? = null,
        extraText: String? = null,
        extras: Map<String, String> = emptyMap(),
        categories: Set<String> = emptySet(),
        scheme: String? = null,
    ): Boolean {
        val a = action.orEmpty()
        val isMain = a.isEmpty() || a == "android.intent.action.MAIN"
        if (!isMain) return false
        if (categories.any { it.equals("android.intent.category.APP_BROWSER", true) }) return false
        return !hasHandoffPayload(url, extraText, extras, scheme)
    }

    /** EXTRA_TEXT (or its string-extra copy) holding a link: only download managers' handoffs send this on a VIEW. */
    fun hasDownloaderMarkers(extraText: String?, extras: Map<String, String> = emptyMap()): Boolean {
        val text = extraText ?: extras["android.intent.extra.TEXT"]
        return !text.isNullOrBlank() && !urlFrom(null, null, text, emptyMap()).isNullOrBlank()
    }

    /**
     * Item 150: an ordinary link opened from another app because BDDM is the default browser:
     * VIEW + http(s) data, no MIME that points at a file, no download signals, no download-manager markers.
     */
    fun isBrowserLinkOpen(
        action: String?,
        url: String?,
        mime: String? = null,
        extras: Map<String, String> = emptyMap(),
        scheme: String? = null,
        extraText: String? = null,
    ): Boolean {
        if (action != ACTION_VIEW) return false
        val sch = (scheme ?: schemeOf(url)).orEmpty().lowercase()
        if (sch != "http" && sch != "https") return false
        return route(action, url, mime, extras = extras, scheme = scheme, extraText = extraText) == Route.Browser
    }

    fun hasDownloadSignals(mime: String?, url: String?, extras: Map<String, String> = emptyMap()): Boolean {
        if (isDownloadMime(mime) && !isBrowseMime(mime)) return true
        val u = url.orEmpty()
        if (DownloadTabPolicy.isLikelyDownloadUrl(u) || YtDlp.looksLikeMedia(u) || YtDlp.isHlsOrDash(u)) return true
        if (!extra(extras, "content-disposition", "Content-Disposition", "Content-disposition").isNullOrBlank()) return true
        if (parseSize(extra(extras, "content-length", "Content-Length", "Content-length", "size", "file_size", "fileSize")) > 0) return true
        // Kiwi/Vivaldi DownloadDialogBridge always puts the suggested name here.
        if (!extra(extras, "com.android.extra.filename", "filename").isNullOrBlank()) return true
        extra(extras, "title")?.let { if (it.contains('.') && !it.startsWith("http", true)) return true }
        return false
    }

    /**
     * True when another app started MainActivity or BrowserActivity by component
     * (Vivaldi/Kiwi setClassName of the activity saved from ACTION_PICK_ACTIVITY)
     * and handed over a URL to download. These activities have no implicit http
     * VIEW filter, so an external ACTION_VIEW can only arrive this way.
     * Internal forwards, APP_BROWSER and WEB_SEARCH are not handoffs.
     */
    fun isExplicitComponentHandoff(
        action: String?,
        url: String?,
        mime: String? = null,
        isInternalLaunch: Boolean = false,
        extras: Map<String, String> = emptyMap(),
        categories: Set<String> = emptySet(),
        scheme: String? = null,
        extraText: String? = null,
    ): Boolean {
        if (isInternalLaunch) return false
        if (action == "android.intent.action.WEB_SEARCH") return false
        if (action == "android.intent.action.MAIN" &&
            categories.any { it.equals("android.intent.category.APP_BROWSER", true) } &&
            !hasHandoffPayload(url, extraText, extras, scheme)
        ) return false
        if (action == ACTION_SEND || action == ACTION_SEND_MULTIPLE || action == ACTION_DOWNLOAD) {
            return hasHandoffPayload(url, extraText, extras, scheme)
        }
        if (action == ACTION_VIEW) {
            if (urlFrom(action, url, extraText, extras).isNullOrBlank() &&
                (scheme ?: schemeOf(url)).orEmpty().lowercase() !in setOf("file", "content")
            ) return false
            return true
        }
        // getLaunchIntentForPackage + setData/EXTRA_TEXT lands as ACTION_MAIN.
        return hasHandoffPayload(url, extraText, extras, scheme)
    }

    fun shouldConfirmFromBrowser(
        action: String?,
        url: String?,
        mime: String?,
        isInternalLaunch: Boolean,
        extras: Map<String, String> = emptyMap(),
        categories: Set<String> = emptySet(),
        scheme: String? = null,
        extraText: String? = null,
    ): Boolean = route(action, url, mime, isInternalLaunch, extras, categories, scheme, extraText) == Route.Popup

    fun schemeOf(url: String?): String? {
        val u = url?.trim().orEmpty()
        val i = u.indexOf(':')
        if (i <= 0) return null
        val s = u.substring(0, i).lowercase()
        return if (s.all { it.isLetter() }) s else null
    }

    fun urlFrom(action: String?, dataString: String?, extraText: String?, extras: Map<String, String> = emptyMap()): String? {
        val candidates = listOf(
            dataString,
            extraText,
            extras["android.intent.extra.TEXT"],
            extras["url"],
            extras["android.intent.extra.ORIGINATING_URI"],
            extras["android.intent.extra.REFERRER"],
        )
        for (raw in candidates) {
            val v = raw?.trim().orEmpty()
            if (v.startsWith("http://", true) || v.startsWith("https://", true)) return v
            extractUrl(v)?.let { return it }
        }
        val data = dataString?.trim().orEmpty()
        if (data.startsWith("magnet:", true)) return data
        return null
    }

    fun parse(
        action: String?,
        dataString: String?,
        extraText: String?,
        mime: String?,
        extras: Map<String, String>,
    ): Parsed? {
        val url = urlFrom(action, dataString, extraText) ?: return null
        if (url.startsWith("magnet:", true)) return null
        val headers = headersFromExtras(extras)
        val referer = firstHeader(headers, "Referer", "Referrer")
        val disp = extra(extras, "content-disposition", "Content-Disposition", "Content-disposition")
        val title = extra(
            extras,
            "android.intent.extra.TITLE", "android.intent.extra.SUBJECT",
            "com.android.extra.filename", "filename", "title",
        )
        val fileName = guessFileName(url, disp, mime, title)
        val size = listOf(
            "content-length", "Content-Length", "Content-length",
            "size", "file_size", "fileSize", "extra_size",
        ).map { parseSize(extra(extras, it)) }.firstOrNull { it > 0 } ?: 0L
        val kind = if (YtDlp.isSitePage(url) || YtDlp.looksLikeMedia(url) || YtDlp.isHlsOrDash(url))
            PendingDownload.Kind.Video else PendingDownload.Kind.File
        return Parsed(
            url = url,
            fileName = fileName,
            size = size,
            referer = referer,
            headers = headers,
            kind = kind,
        )
    }

    fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val star = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""", RegexOption.IGNORE_CASE).find(header)
        if (star != null) {
            val raw = star.groupValues[1].trim().trim('"')
            return sanitizeName(decodeRfc5987(raw)).ifBlank { null }
        }
        val fn = Regex("""filename\s*=\s*"([^"]+)"|filename\s*=\s*([^;\s]+)""", RegexOption.IGNORE_CASE).find(header)
            ?: return null
        val raw = fn.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.trim()?.trim('"') ?: return null
        return sanitizeName(raw).ifBlank { null }
    }

    fun guessFileName(url: String, disposition: String? = null, mime: String? = null, title: String? = null): String {
        parseContentDisposition(disposition)?.let { return it }
        val titled = title?.trim().orEmpty()
        if (titled.isNotBlank() && !titled.startsWith("http", true) && titled.contains('.')) {
            return sanitizeName(titled.substringAfterLast('/') .substringAfterLast('\\'))
        }
        val path = url.substringBefore('#').substringBefore('?')
        val last = path.substringAfterLast('/').trim()
        val ext = extFromMime(mime)
        if (last.isNotBlank() && last != "/" && last.contains('.')) return sanitizeName(last)
        if (last.isNotBlank() && last != "/") {
            val name = sanitizeName(last)
            return if (ext != null && !name.contains('.')) "$name.$ext" else name
        }
        return if (ext != null) "download.$ext" else "download"
    }

    fun parseSize(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val s = raw.trim().replace(",", "")
        s.toLongOrNull()?.let { return if (it > 0) it else 0L }
        val m = Regex("""^([0-9]*\.?[0-9]+)\s*([KMGT]i?B?)?$""", RegexOption.IGNORE_CASE).find(s) ?: return 0L
        val n = m.groupValues[1].toDoubleOrNull() ?: return 0L
        val mul = when (m.groupValues[2].uppercase()) {
            "K", "KB", "KIB" -> 1024.0
            "M", "MB", "MIB" -> 1024.0 * 1024.0
            "G", "GB", "GIB" -> 1024.0 * 1024.0 * 1024.0
            "T", "TB", "TIB" -> 1024.0 * 1024.0 * 1024.0 * 1024.0
            else -> 1.0
        }
        val bytes = (n * mul).toLong()
        return if (bytes > 0) bytes else 0L
    }

    fun headersFromExtras(extras: Map<String, String>): Map<String, String> {
        val out = linkedMapOf<String, String>()
        extra(extras, "com.android.browser.headers")?.let { out.putAll(parseHeaderBlock(it)) }
        extra(extras, "headers")?.let { if (it.contains(':')) out.putAll(parseHeaderBlock(it)) }
        cookieOf(extras)?.let { out["Cookie"] = it }
        extra(extras, "User-Agent", "User-agent", "user-agent", "userAgent", "ua")?.let { out["User-Agent"] = it }
        extra(extras, "Referer", "Referrer", "referer", "referrer")?.let { out["Referer"] = it }
        extra(extras, "Origin", "origin")?.let { out["Origin"] = it }
        return out.filterValues { it.isNotBlank() }
    }

    fun parseHeaderBlock(raw: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        raw.split('\n', '\r', ';').map { it.trim() }.filter { it.contains(':') }.forEach { line ->
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':').trim()
            if (key.isNotBlank() && value.isNotBlank()) {
                val canon = when (key.lowercase()) {
                    "cookie", "cookies" -> "Cookie"
                    "user-agent" -> "User-Agent"
                    "referer", "referrer" -> "Referer"
                    "origin" -> "Origin"
                    else -> key
                }
                out[canon] = value
            }
        }
        return out
    }

    private fun cookieOf(extras: Map<String, String>): String? =
        extra(extras, "Cookie", "cookie", "Cookies", "cookies")

    private fun extra(map: Map<String, String>, vararg keys: String): String? {
        val lower = map.entries.associate { it.key.lowercase() to it.value }
        for (k in keys) {
            val v = map[k] ?: lower[k.lowercase()]
            if (!v.isNullOrBlank()) return v.trim()
        }
        return null
    }

    private fun firstHeader(headers: Map<String, String>, vararg keys: String): String {
        val lower = headers.entries.associate { it.key.lowercase() to it.value }
        for (k in keys) {
            val v = headers[k] ?: lower[k.lowercase()]
            if (!v.isNullOrBlank()) return v
        }
        return ""
    }

    fun extFromMime(mime: String?): String? {
        val m = mime?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        return when (m) {
            "video/mp4", "video/mpeg" -> "mp4"
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            "audio/mpeg" -> "mp3"
            "audio/mp4", "audio/aac" -> "m4a"
            "audio/ogg" -> "ogg"
            "application/pdf" -> "pdf"
            "application/zip" -> "zip"
            "application/vnd.android.package-archive" -> "apk"
            "application/x-7z-compressed" -> "7z"
            "application/x-rar-compressed", "application/vnd.rar" -> "rar"
            "application/gzip" -> "gz"
            "application/x-iso9660-image" -> "iso"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "application/octet-stream" -> null
            else -> null
        }
    }

    fun sanitizeName(raw: String): String {
        val cleaned = raw.replace(Regex("""[\\/]+"""), " ").replace(Regex("""[\u0000-\u001f]"""), "").trim()
        return cleaned.trim('.', ' ').ifBlank { "download" }
    }

    fun decodeRfc5987(raw: String): String = try {
        java.net.URLDecoder.decode(raw, Charsets.UTF_8.name())
    } catch (_: Exception) {
        raw
    }
}
