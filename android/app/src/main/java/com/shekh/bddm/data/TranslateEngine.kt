package com.shekh.bddm.data

import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Item 207: translates page text with Google Translate's public endpoints (no API key).
 * Requests are made here, from the app, not by page-side fetch, so a site's CSP cannot block them.
 *
 * Order:
 *  1. POST translate.googleapis.com/translate_a/t?client=dict-chrome-ex with one "q" per string.
 *     The answer has one translation per string, so the batch always stays aligned.
 *  2. POST translate.googleapis.com/translate_a/single?client=gtx with the strings joined by
 *     newlines (only used when no string contains a line break), split back by lines.
 *  3. clients5.google.com/translate_a/t, same multi-"q" form.
 *  4. If a batch still fails, it is split in half and retried; a single string that fails stays as it was.
 * Results are kept in an in-memory LRU cache per target language.
 */
object TranslateEngine {
    const val MAX_BATCH_CHARS = 2000
    const val MAX_BATCH_ITEMS = 40
    private const val TIMEOUT_MS = 12_000
    private const val CACHE_SIZE = 4000
    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

    /** Target languages offered in the translate bar. */
    val LANGUAGES: List<Pair<String, String>> = listOf(
        "en" to "English",
        "bn" to "Bengali",
        "hi" to "Hindi",
        "ar" to "Arabic",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "pt" to "Portuguese",
        "ru" to "Russian",
        "ja" to "Japanese",
        "zh-CN" to "Chinese",
        "id" to "Indonesian",
    )

    fun languageName(code: String): String = LANGUAGES.firstOrNull { it.first == code }?.second ?: code

    fun isSupported(code: String): Boolean = LANGUAGES.any { it.first == code }

    private val cache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > CACHE_SIZE
    }

    fun cached(lang: String, text: String): String? = synchronized(cache) { cache[lang + "\u0000" + text] }

    fun putCache(lang: String, text: String, translated: String) {
        synchronized(cache) { cache[lang + "\u0000" + text] = translated }
    }

    fun clearCache() = synchronized(cache) { cache.clear() }

    fun cacheSize(): Int = synchronized(cache) { cache.size }

    /** Splits [items] into batches of at most [maxChars] characters and [maxItems] strings. */
    fun batches(items: List<String>, maxChars: Int = MAX_BATCH_CHARS, maxItems: Int = MAX_BATCH_ITEMS): List<List<String>> {
        val out = ArrayList<List<String>>()
        var cur = ArrayList<String>()
        var chars = 0
        for (s in items) {
            if (cur.isNotEmpty() && (chars + s.length > maxChars || cur.size >= maxItems)) {
                out.add(cur); cur = ArrayList(); chars = 0
            }
            cur.add(s); chars += s.length + 1
        }
        if (cur.isNotEmpty()) out.add(cur)
        return out
    }

    fun formBody(items: List<String>): String =
        items.joinToString("&") { "q=" + URLEncoder.encode(it, "UTF-8") }

    /** Multi-"q" answers: [["t1","lang"],["t2","lang"]] or, for a single string, ["t1","lang"] / "t1". */
    fun parseMulti(body: String, expected: Int): List<String>? {
        return try {
            val a = JSONArray(body.trim())
            if (expected == 1 && a.length() > 0 && a.opt(0) is String) {
                return listOf(a.getString(0))
            }
            if (a.length() != expected) return null
            val out = ArrayList<String>(expected)
            for (i in 0 until a.length()) {
                val e = a.opt(i)
                when (e) {
                    is JSONArray -> out.add(e.optString(0))
                    is String -> out.add(e)
                    else -> return null
                }
            }
            out
        } catch (_: Exception) { null }
    }

    /** "single" answers: [[[seg, orig, ...], ...], ...] — segments are joined. */
    fun parseSingle(body: String): String? {
        return try {
            val a = JSONArray(body.trim())
            val segs = a.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until segs.length()) {
                val s = segs.optJSONArray(i) ?: continue
                if (!s.isNull(0)) sb.append(s.optString(0))
            }
            sb.toString().takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }
    }

    /** Splits a newline-joined translation back into [expected] lines, or null when the count differs. */
    fun splitLines(text: String, expected: Int): List<String>? {
        val lines = text.replace("\r", "").split("\n").map { it.trim() }
        val trimmed = if (lines.size == expected + 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
        return if (trimmed.size == expected) trimmed else null
    }

    /** Network transport, replaceable in tests. Returns HTTP status and body; throws on network errors. */
    fun interface Transport {
        fun post(url: String, body: String): Pair<Int, String>
    }

    private val defaultTransport = Transport { url, body ->
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = false
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            c.setRequestProperty("User-Agent", UA)
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            code to text
        } finally {
            c.disconnect()
        }
    }

    @Volatile var transport: Transport = defaultTransport

    private fun multiT(host: String, lang: String, items: List<String>): List<String>? = try {
        val (code, body) = transport.post(
            "https://$host/translate_a/t?client=dict-chrome-ex&sl=auto&tl=" + URLEncoder.encode(lang, "UTF-8"),
            formBody(items),
        )
        if (code == 200) parseMulti(body, items.size) else null
    } catch (_: IOException) { null } catch (_: Exception) { null }

    private fun singleGtx(lang: String, items: List<String>): List<String>? {
        if (items.any { it.contains('\n') || it.contains('\r') }) return null
        return try {
            val (code, body) = transport.post(
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=" +
                    URLEncoder.encode(lang, "UTF-8") + "&dt=t",
                formBody(listOf(items.joinToString("\n"))),
            )
            if (code != 200) null else parseSingle(body)?.let { splitLines(it, items.size) }
        } catch (_: Exception) { null }
    }

    private fun translateBatch(lang: String, items: List<String>): List<String>? {
        multiT("translate.googleapis.com", lang, items)?.let { return it }
        singleGtx(lang, items)?.let { return it }
        multiT("clients5.google.com", lang, items)?.let { return it }
        return null
    }

    private fun translateWithSplit(lang: String, items: List<String>, depth: Int = 0): List<String> {
        if (items.isEmpty()) return emptyList()
        translateBatch(lang, items)?.let { return it }
        if (items.size == 1 || depth > 6) return items
        val mid = items.size / 2
        return translateWithSplit(lang, items.subList(0, mid), depth + 1) +
            translateWithSplit(lang, items.subList(mid, items.size), depth + 1)
    }

    /**
     * Translates [items] into [lang], keeping order. Strings that could not be translated are
     * returned unchanged. Uses and fills the cache.
     */
    fun translate(lang: String, items: List<String>): List<String> {
        val result = arrayOfNulls<String>(items.size)
        val missing = LinkedHashMap<String, MutableList<Int>>()
        items.forEachIndexed { i, s ->
            val c = cached(lang, s)
            if (c != null) result[i] = c else missing.getOrPut(s) { ArrayList() }.add(i)
        }
        val uniq = missing.keys.toList()
        for (batch in batches(uniq)) {
            val out = translateWithSplit(lang, batch)
            batch.forEachIndexed { k, src ->
                val t = out.getOrNull(k) ?: src
                if (t != src) putCache(lang, src, t)
                missing[src]?.forEach { idx -> result[idx] = t }
            }
        }
        return items.indices.map { result[it] ?: items[it] }
    }

    /** Parses the JSON array of strings sent by the page. */
    fun parseRequest(json: String): List<String> = try {
        val a = JSONArray(json)
        (0 until a.length()).map { a.optString(it) }
    } catch (_: Exception) { emptyList() }

    fun toJson(items: List<String>): String = JSONArray().also { a -> items.forEach { a.put(it) } }.toString()

}
