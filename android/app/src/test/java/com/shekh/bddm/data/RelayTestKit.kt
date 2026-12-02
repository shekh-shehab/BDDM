package com.shekh.bddm.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

// Shared by the item 62 and 64 tests: memory storage, a pretend Keystore and an in-memory relay.

class MemKv : PairingKv {
    val m = HashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}
/** Pretend Keystore: reversible, and visibly not the raw secret. Can be "lost" like a restored backup. */
class FakeCipher : SecretCipher {
    var lost = false
    override fun wrap(plain: ByteArray) = "enc:" + Base64.getEncoder().encodeToString(plain.reversedArray())
    override fun unwrap(text: String): ByteArray? =
        if (lost) null else Base64.getDecoder().decode(text.removePrefix("enc:")).reversedArray()
}

class FakeRelay {
    val boxes = HashMap<String, MutableList<Pair<String, ByteArray>>>()
    val deletedChannels = ArrayList<String>()
    @Volatile var status = 200
    @Volatile var statusJson = """{"now":1,"pc":{"lastSeen":null,"online":false,"queued":0},"phone":{"lastSeen":null,"online":false,"queued":0}}"""
    val msgIds = HashSet<String>()
    var next = 0
    private val sock = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val url get() = "http://127.0.0.1:${sock.localPort}"
    private val thread = Thread {
        while (!sock.isClosed) {
            try { sock.accept().use { serve(it) } } catch (_: Exception) {}
        }
    }.apply { isDaemon = true; start() }

    private fun serve(c: java.net.Socket) {
        val inp = java.io.BufferedInputStream(c.getInputStream())
        fun line(): String {
            val sb = StringBuilder()
            while (true) { val b = inp.read(); if (b < 0 || b == '\n'.code) break; if (b != '\r'.code) sb.append(b.toChar()) }
            return sb.toString()
        }
        val (method, path) = line().split(" ").let { it[0] to it[1] }
        val headers = HashMap<String, String>()
        while (true) { val l = line(); if (l.isEmpty()) break; headers[l.substringBefore(":").lowercase()] = l.substringAfter(":").trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) { val r = inp.read(it, n, it.size - n); if (r < 0) break; n += r } }
        val (code, text) = synchronized(this) { handle(method, path.substringBefore("?"), headers, body) }
        val out = text.toByteArray()
        c.getOutputStream().apply {
            write("HTTP/1.1 $code X\r\nContent-Type: application/json\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(out); flush()
        }
    }

    private fun handle(method: String, path: String, headers: Map<String, String>, body: ByteArray): Pair<Int, String> {
        if (status != 200) return status to """{"error":"nope"}"""
        if (headers["authorization"]?.startsWith("Bearer ") != true) return 401 to """{"error":"unauthorized"}"""
        val parts = path.trim('/').split('/') // v1 ch box msgs
        val ch = parts[1]
        val key = "$ch/${parts.getOrNull(2)}"
        return when {
            method == "DELETE" -> { deletedChannels += ch; boxes.keys.removeAll { it.startsWith("$ch/") }; 200 to "{}" }
            method == "POST" && parts.last() == "msgs" && headers["x-bddm-msg-id"]?.let { !msgIds.add("$key/$it") } == true ->
                200 to """{"id":"dup","duplicate":true}"""
            method == "POST" && parts.last() == "msgs" -> {
                boxes.getOrPut(key) { ArrayList() } += (++next).toString() to body
                201 to """{"id":"$next"}"""
            }
            method == "GET" && parts.getOrNull(2) == "status" -> 200 to statusJson
            method == "GET" -> {
                val arr = JSONArray()
                boxes[key].orEmpty().forEach { (id, b) -> arr.put(JSONObject().put("id", id).put("body", RelayCrypto.b64(b))) }
                200 to JSONObject().put("messages", arr).put("more", false).toString()
            }
            parts.last() == "ack" -> {
                val a = JSONObject(String(body)).getJSONArray("ids")
                val ids = (0 until a.length()).map { a.getString(it) }
                boxes[key]?.removeAll { it.first in ids }
                200 to """{"deleted":${ids.size}}"""
            }
            else -> 404 to "{}"
        }
    }
    fun stop() { sock.close() }
}

