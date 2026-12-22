package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class Item205To207Test {

    private val mobile =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Mobile Safari/537.36"

    // ---------- Item 206: desktop User-Agent ----------

    @Test
    fun desktopUaKeepsChromeVersionAndDropsMobile() {
        val d = DesktopSite.desktopUa(mobile)
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.6778.135 Safari/537.36",
            d,
        )
        assertTrue(DesktopSite.isDesktopUa(d))
        assertFalse(DesktopSite.isDesktopUa(mobile))
    }

    @Test
    fun uaFollowsTabToggle() {
        assertEquals(mobile, DesktopSite.uaFor(mobile, false))
        assertTrue(DesktopSite.uaFor(mobile, true).contains("X11; Linux x86_64"))
        // toggling back gives exactly the mobile UA again
        assertEquals(mobile, DesktopSite.uaFor(mobile, false))
    }

    @Test
    fun desktopUaFallsBackWhenVersionMissing() {
        assertTrue(DesktopSite.desktopUa("Mozilla/5.0 (Linux; Android 10)").contains("Chrome/120.0.0.0"))
    }

    @Test
    fun downloadsKeepMobileUaInDesktopMode() {
        val desktop = DesktopSite.desktopUa(mobile)
        assertEquals(mobile, DesktopSite.downloadUa(desktop, mobile))
        assertEquals(mobile, DesktopSite.downloadUa(mobile, mobile))
        assertEquals(mobile, DesktopSite.downloadUa("", mobile))
        assertEquals(mobile, DesktopSite.downloadUa(null, mobile))
    }

    @Test
    fun desktopModeIsPerTabAndDefaultsOff() {
        val a = TabState()
        val b = TabState()
        assertFalse(a.desktopMode)
        a.desktopMode = true
        assertTrue(a.desktopMode)
        assertFalse(b.desktopMode)
        a.desktopMode = false
        assertFalse(a.desktopMode)
    }

    @Test
    fun desktopViewportScriptUsesWideWidth() {
        assertTrue(DesktopSite.JS.contains("width=' + W") || DesktopSite.JS.contains("'width=' + W"))
        assertTrue(DesktopSite.JS.contains("var W = 1280;"))
        assertTrue(DesktopSite.JS.contains("BDDMDesktop.on()"))
        assertEquals("BDDMDesktop", DesktopSite.BRIDGE_NAME)
    }

    // ---------- Item 207: translator batching, parsing, cache, fallback ----------

    @Test
    fun batchesRespectCharAndItemLimits() {
        val items = (1..100).map { "文本$it" }
        val b = TranslateEngine.batches(items, 2000, 40)
        assertEquals(100, b.sumOf { it.size })
        assertEquals(items, b.flatten())
        assertTrue(b.all { it.size <= 40 })
        val long = List(10) { "字".repeat(700) }
        val b2 = TranslateEngine.batches(long, 2000, 40)
        assertTrue(b2.all { it.size == 1 || it.sumOf { s -> s.length + 1 } <= 2000 })
        assertEquals(long, b2.flatten())
        assertTrue(TranslateEngine.batches(emptyList()).isEmpty())
    }

    @Test
    fun parsesMultiQResponsesAligned() {
        val body = """[["New model released","zh-CN"],["Enter an idea, script or upload a reference","zh-CN"],["Agent mode","zh-CN"],["Authoring settings","zh-CN"],["Creative video reproduction","zh-CN"]]"""
        assertEquals(
            listOf("New model released", "Enter an idea, script or upload a reference", "Agent mode", "Authoring settings", "Creative video reproduction"),
            TranslateEngine.parseMulti(body, 5),
        )
        assertNull(TranslateEngine.parseMulti(body, 4))
        assertEquals(listOf("New model released"), TranslateEngine.parseMulti("""[["New model released","zh-CN"]]""", 1))
        assertEquals(listOf("Hello"), TranslateEngine.parseMulti("""["Hello","zh-CN"]""", 1))
        assertNull(TranslateEngine.parseMulti("<html>Sorry...</html>", 1))
        assertEquals(
            listOf("নতুন মডেল প্রকাশ", "এজেন্ট মোড"),
            TranslateEngine.parseMulti("""[["নতুন মডেল প্রকাশ","zh-CN"],["এজেন্ট মোড","zh-CN"]]""", 2),
        )
    }

    @Test
    fun parsesSingleGtxResponsesAndSplitsLines() {
        val body = """[[["New model release\n","全新模型发布\n",null,null,3],["Enter ideas\n","输入想法\n",null,null,3],["Agent mode","Agent 模式",null,null,3]],null,"zh-CN"]"""
        val text = TranslateEngine.parseSingle(body)
        assertNotNull(text)
        assertEquals(listOf("New model release", "Enter ideas", "Agent mode"), TranslateEngine.splitLines(text!!, 3))
        assertNull(TranslateEngine.splitLines("a\nb", 3))
        assertNull(TranslateEngine.parseSingle("not json"))
    }

    @Test
    fun formBodyRepeatsQAndEncodes() {
        val body = TranslateEngine.formBody(listOf("全新模型发布", "a b&c=d"))
        assertEquals(2, Regex("(^|&)q=").findAll(body).count())
        assertTrue(body.contains("a+b%26c%3Dd"))
    }

    @Test
    fun requestJsonRoundTrip() {
        val items = listOf("全新模型发布", "quote \" and \\ slash", "line\nbreak")
        assertEquals(items, TranslateEngine.parseRequest(TranslateEngine.toJson(items)))
        assertTrue(TranslateEngine.parseRequest("garbage").isEmpty())
    }

    private class FakeTransport(val handler: (url: String, body: String) -> Pair<Int, String>) : TranslateEngine.Transport {
        val calls = CopyOnWriteArrayList<String>()
        override fun post(url: String, body: String): Pair<Int, String> {
            calls.add(url)
            return handler(url, body)
        }
    }

    private fun qs(body: String): List<String> =
        body.split("&").filter { it.startsWith("q=") }.map { java.net.URLDecoder.decode(it.substring(2), "UTF-8") }

    private fun multiAnswer(url: String, body: String): Pair<Int, String> {
        val list = qs(body)
        val dict = mapOf(
            "全新模型发布" to "New model released",
            "输入想法、剧本或上传参考" to "Enter ideas, scripts or upload references",
            "Agent 模式" to "Agent mode",
            "创作设置" to "Creation settings",
            "创意视频复刻" to "Creative video reproduction",
        )
        return 200 to list.joinToString(",", "[", "]") { "[\"" + (dict[it] ?: "T:$it") + "\",\"zh-CN\"]" }
    }

    @Test
    fun translatesWithCacheAndKeepsOrderAndDuplicates() {
        TranslateEngine.clearCache()
        val fake = FakeTransport { url, body ->
            if (url.contains("/translate_a/t") && url.contains("translate.googleapis.com")) multiAnswer(url, body) else 429 to "Sorry"
        }
        TranslateEngine.transport = fake
        try {
            val input = listOf("全新模型发布", "Agent 模式", "全新模型发布", "创作设置")
            val out = TranslateEngine.translate("en", input)
            assertEquals(listOf("New model released", "Agent mode", "New model released", "Creation settings"), out)
            val n = fake.calls.size
            // second time: served from cache, no network
            assertEquals(out, TranslateEngine.translate("en", input))
            assertEquals(n, fake.calls.size)
            assertEquals("New model released", TranslateEngine.cached("en", "全新模型发布"))
            // another language is cached separately
            TranslateEngine.translate("bn", listOf("全新模型发布"))
            assertEquals(n + 1, fake.calls.size)
        } finally {
            TranslateEngine.transport = TranslateEngine.Transport { u, b -> error("unused $u $b") }
            TranslateEngine.clearCache()
        }
    }

    @Test
    fun fallsBackToGtxThenClients5() {
        TranslateEngine.clearCache()
        val fake = FakeTransport { url, body ->
            when {
                url.startsWith("https://translate.googleapis.com/translate_a/t") -> 429 to "Sorry"
                url.contains("/translate_a/single") -> 200 to """[[["Hello\nWorld","你好\n世界",null,null,3]],null,"zh-CN"]"""
                else -> 500 to ""
            }
        }
        TranslateEngine.transport = fake
        try {
            assertEquals(listOf("Hello", "World"), TranslateEngine.translate("en", listOf("你好", "世界")))
            assertTrue(fake.calls.any { it.contains("client=gtx") })
        } finally { TranslateEngine.clearCache() }

        val fake2 = FakeTransport { url, body ->
            if (url.startsWith("https://clients5.google.com")) multiAnswer(url, body) else 429 to "Sorry"
        }
        TranslateEngine.transport = fake2
        try {
            assertEquals(listOf("Agent mode"), TranslateEngine.translate("en", listOf("Agent 模式")))
            assertTrue(fake2.calls.any { it.startsWith("https://clients5.google.com") })
        } finally { TranslateEngine.clearCache() }
    }

    @Test
    fun misalignedGtxLinesFallThroughAndFailuresKeepOriginal() {
        TranslateEngine.clearCache()
        // gtx merges two lines into one -> count mismatch -> ignored, clients5 fails -> originals kept
        val fake = FakeTransport { url, body ->
            if (url.contains("/translate_a/single") && qs(body).single().contains("\n")) 200 to """[[["Hello World","你好\n世界",null,null,3]],null,"zh-CN"]""" else 429 to "Sorry"
        }
        TranslateEngine.transport = fake
        try {
            assertEquals(listOf("你好", "世界"), TranslateEngine.translate("en", listOf("你好", "世界")))
            assertNull(TranslateEngine.cached("en", "你好"))
        } finally { TranslateEngine.clearCache() }
    }

    @Test
    fun failedBatchIsSplitUntilSingleStringsSucceed() {
        TranslateEngine.clearCache()
        // Batches bigger than 1 fail on the multi-q endpoint; single strings succeed.
        val fake = FakeTransport { url, body ->
            val list = qs(body)
            if (url.startsWith("https://translate.googleapis.com/translate_a/t") && list.size == 1) multiAnswer(url, body)
            else if (url.startsWith("https://translate.googleapis.com/translate_a/t")) 413 to ""
            else 429 to "Sorry"
        }
        TranslateEngine.transport = fake
        try {
            val input = listOf("全新模型发布", "Agent 模式", "创作设置", "创意视频复刻")
            assertEquals(listOf("New model released", "Agent mode", "Creation settings", "Creative video reproduction"), TranslateEngine.translate("en", input))
        } finally { TranslateEngine.clearCache() }
    }

    @Test
    fun languageListIsEnglishAndHasBengali() {
        assertEquals("en", TranslateEngine.LANGUAGES.first().first)
        assertTrue(TranslateEngine.isSupported("bn"))
        assertFalse(TranslateEngine.isSupported("xx"))
        assertEquals("Bengali", TranslateEngine.languageName("bn"))
        TranslateEngine.LANGUAGES.forEach { (_, name) -> assertTrue(name, name.all { it.code < 128 }) }
    }

    // ---------- Items 205 / 206 / 207: page scripts in jsdom (when node + jsdom are on the box) ----------

    @Test
    fun pageScriptsPassJsdomChecks() {
        val dir = File("/workspace/gb89/js")
        if (!File(dir, "test.cjs").exists() || !File("/workspace/gb89/node_modules/jsdom").exists()) return
        // refresh extracted scripts from the current sources
        fun extract(path: String): String {
            val s = File(path).readText()
            val i = s.indexOf("const val JS = \"\"\"") + "const val JS = \"\"\"".length
            val j = s.indexOf("\"\"\"", i)
            return s.substring(i, j).replace("\$" + "{DESKTOP_WIDTH}", "1280")
        }
        val base = "src/main/java/com/shekh/bddm/"
        val root = if (File(base).exists()) "" else "app/"
        File(dir, "translate.js").writeText(extract(root + base + "browser/PageTranslator.kt"))
        File(dir, "desktop.js").writeText(extract(root + base + "data/DesktopSite.kt"))
        val p = ProcessBuilder("node", "test.cjs").directory(dir).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertEquals(out, 0, p.waitFor())
        assertTrue(out, out.contains("0 failed"))
    }
}
