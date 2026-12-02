package com.shekh.bddm.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.URLEncoder
import java.util.Base64

/** Item 62: QR parsing, relay crypto (against the spec's public test vectors), secure storage and the pairing handshake. */
class PhonePairingTest {
    // ---- the spec's public test vectors (docs/PHONE-PC-RELAY.md) ----
    private val vecSecret = ByteArray(32) { it.toByte() }
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun keysMatchSpecVectors() {
        assertEquals("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8", RelayCrypto.b64(vecSecret))
        val k = RelayCrypto.derive(vecSecret)
        assertEquals("HY5ZqJKvTzDY_uBJzw103Q", k.channel)
        assertEquals("yMKXBgLk7rfN_9h3Xm0dx2QHZe8U8fQZrpb033-1ZfM", k.token)
        assertEquals("7baf15363cf6974229612a628792141b89b755ab7f1be4756576e1610f23de3c", hex(k.encKey))
    }

    @Test fun sealMatchesSpecVectorAndOpens() {
        val k = RelayCrypto.derive(vecSecret)
        val plain = """{"v":1,"id":"test","type":"link","sentAt":0,"url":"https://example.com/file.zip"}""".toByteArray()
        val env = RelayCrypto.seal(k, "pc", plain, unhex("a0a1a2a3a4a5a6a7a8a9aaab"))
        assertEquals(
            "01a0a1a2a3a4a5a6a7a8a9aaab4f5bae8fd1ad21ced3b183e20a3878f1f11c3eff6f6f3ef523cc64a1d78816c3e85d8076179e74790a2be6db96e9372be4db78008282b0c66c6f9b1e3dc20db49727c0c7f07c0e20126866abfb1a2178cf57ebe0440c6d18f9db6e07003a9d4314",
            hex(env),
        )
        assertArrayEquals(plain, RelayCrypto.open(k, "pc", env))
    }

    @Test fun envelopeIsBoundToItsMailboxAndChannelAndNotTamperedWith() {
        val k = RelayCrypto.derive(vecSecret)
        val env = RelayCrypto.seal(k, "pc", "hi".toByteArray())
        assertNull("another mailbox", RelayCrypto.open(k, "phone", env))
        val other = RelayCrypto.derive(ByteArray(32) { 9 })
        assertNull("another channel", RelayCrypto.open(other, "pc", env))
        val bad = env.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull("tampered", RelayCrypto.open(k, "pc", bad))
        assertNull("too short", RelayCrypto.open(k, "pc", byteArrayOf(1, 2, 3)))
        assertNull("wrong version", RelayCrypto.open(k, "pc", env.copyOf().also { it[0] = 2 }))
    }

    @Test fun nonceIsRandomPerMessage() {
        val k = RelayCrypto.derive(vecSecret)
        assertFalse(RelayCrypto.seal(k, "pc", "x".toByteArray()).contentEquals(RelayCrypto.seal(k, "pc", "x".toByteArray())))
    }

    @Test fun keysNeverPrintTheToken() {
        val k = RelayCrypto.derive(vecSecret)
        assertFalse(k.toString().contains(k.token))
        assertFalse(PairingInfo("https://r.example", vecSecret, "PC").toString().contains(RelayCrypto.b64(vecSecret)))
    }

    // ---- QR text ----
    private fun qr(relay: String = "https://bddm-relay.shekhshehab98.workers.dev", k: String = RelayCrypto.b64(vecSecret), n: String = "DESKTOP-1") =
        "bddm-pair:1?r=${URLEncoder.encode(relay, "UTF-8")}&k=$k&n=${URLEncoder.encode(n, "UTF-8")}"

    @Test fun parsesAPcQrCode() {
        val i = PairingQr.parse(qr(n = "Sheikh's PC & more"))!!
        assertEquals("https://bddm-relay.shekhshehab98.workers.dev", i.relay)
        assertArrayEquals(vecSecret, i.secret)
        assertEquals("Sheikh's PC & more", i.pcName)
    }

    @Test fun parsesTheExactTextTheGoAppMakes() {
        // Produced by pairQRText() in phonepair.go (url.Values.Encode: sorted keys, + for spaces).
        val text = "bddm-pair:1?k=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8&n=My+PC&r=https%3A%2F%2Fbddm-relay.shekhshehab98.workers.dev"
        val i = PairingQr.parse(text)!!
        assertEquals("My PC", i.pcName)
        assertEquals("https://bddm-relay.shekhshehab98.workers.dev", i.relay)
        assertArrayEquals(vecSecret, i.secret)
    }

    @Test fun rejectsAnythingThatIsNotABddmPairingCode() {
        assertNull(PairingQr.parse("https://example.com"))
        assertNull(PairingQr.parse(""))
        assertNull(PairingQr.parse("bddm-pair:2?r=https%3A%2F%2Fx.example&k=${RelayCrypto.b64(vecSecret)}"))
        assertNull("missing secret", PairingQr.parse("bddm-pair:1?r=https%3A%2F%2Fx.example"))
        assertNull("missing relay", PairingQr.parse("bddm-pair:1?k=${RelayCrypto.b64(vecSecret)}"))
        assertNull("short secret", PairingQr.parse(qr(k = RelayCrypto.b64(ByteArray(16)))))
        assertNull("secret not base64", PairingQr.parse(qr(k = "!!!not-base64!!!")))
    }

    @Test fun relayMustBeHttps() {
        assertNull(PairingQr.parse(qr(relay = "http://relay.example")))
        assertNull(PairingQr.parse(qr(relay = "ftp://relay.example")))
        assertNull(PairingQr.parse(qr(relay = "https://user:pw@relay.example")))
        assertNull(PairingQr.parse(qr(relay = "https://relay.example/?x=1")))
        assertNull(PairingQr.parse(qr(relay = "javascript:alert(1)")))
        assertEquals("https://relay.example:8443", PairingQr.parse(qr(relay = "https://Relay.Example:8443/"))!!.relay)
    }

    @Test fun pcNameIsCleanedAndCapped() {
        assertEquals("your PC", PairingQr.parse(qr(n = ""))!!.pcName)
        assertEquals("AB", PairingQr.cleanName("A\nB\u0000", "x"))
        assertEquals(40, PairingQr.cleanName("x".repeat(100), "y").length)
    }

    // ---- secure storage ----
    private class MemKv : PairingKv {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }
    /** Pretend Keystore: reversible, and visibly not the raw secret. Can be "lost" like a restored backup. */
    private class FakeCipher : SecretCipher {
        var lost = false
        override fun wrap(plain: ByteArray) = "enc:" + Base64.getEncoder().encodeToString(plain.reversedArray())
        override fun unwrap(text: String): ByteArray? =
            if (lost) null else Base64.getDecoder().decode(text.removePrefix("enc:")).reversedArray()
    }

    private val info get() = PairingInfo("https://relay.example", vecSecret, "DESKTOP-1")

    @Test fun savedPairingIsReadableAndStoresNoPlainSecret() {
        val kv = MemKv()
        val p = PhonePairing(kv, FakeCipher()) { 1_700_000_000_000 }
        assertFalse(p.isPaired())
        assertNull(p.state())
        p.save(info)
        assertTrue(p.isPaired())
        assertEquals(PairingState("DESKTOP-1", "https://relay.example", 1_700_000_000_000, false), p.state())
        assertEquals("HY5ZqJKvTzDY_uBJzw103Q", p.keys()!!.channel)
        val stored = kv.m.values.joinToString("|")
        assertFalse("the secret must not be stored as text", stored.contains(RelayCrypto.b64(vecSecret)))
        assertFalse(stored.contains(p.keys()!!.token))
    }

    @Test fun pairingSurvivesRestartAndUnpairClearsIt() {
        val kv = MemKv(); val c = FakeCipher()
        PhonePairing(kv, c).save(info)
        val again = PhonePairing(kv, c)
        assertTrue(again.isPaired())
        again.clear()
        assertFalse(again.isPaired())
        assertTrue(kv.m.isEmpty())
    }

    @Test fun lostKeystoreKeyMeansNotPaired() {
        val kv = MemKv(); val c = FakeCipher()
        val p = PhonePairing(kv, c)
        p.save(info)
        c.lost = true
        assertNull(p.keys())
        assertFalse(p.isPaired())
        assertNull(p.state())
        assertTrue("stale pairing is wiped", kv.m.isEmpty())
    }

    @Test fun confirmKeepsPcNameFromPc() {
        val p = PhonePairing(MemKv(), FakeCipher())
        p.save(info)
        p.markConfirmed("Real PC Name")
        assertEquals(true, p.state()!!.confirmed)
        assertEquals("Real PC Name", p.state()!!.pcName)
        p.markConfirmed("")
        assertEquals("Real PC Name", p.state()!!.pcName)
    }

    // ---- handshake against an in-memory relay ----
    private class FakeRelay {
        val boxes = HashMap<String, MutableList<Pair<String, ByteArray>>>()
        val deletedChannels = ArrayList<String>()
        @Volatile var status = 200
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
                method == "POST" && parts.last() == "msgs" -> {
                    boxes.getOrPut(key) { ArrayList() } += (++next).toString() to body
                    201 to """{"id":"$next"}"""
                }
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

    private lateinit var relay: FakeRelay
    @Before fun up() { relay = FakeRelay() }
    @After fun down() { relay.stop() }

    private fun handshake(p: PhonePairing, name: String = "Pixel 8") = PairingHandshake(p, name)
    private fun pairedPhone(): PhonePairing = PhonePairing(MemKv(), FakeCipher()).also { it.save(PairingInfo(relay.url, vecSecret, "DESKTOP-1")) }
    private val keys get() = RelayCrypto.derive(vecSecret)

    @Test fun helloReachesThePcMailboxEncrypted() {
        val h = handshake(pairedPhone(), "Google Pixel 8")
        assertTrue(h.sendHello())
        val sent = relay.boxes["${keys.channel}/pc"]!!.single().second
        assertFalse("the relay only sees scrambled bytes", String(sent).contains("hello"))
        val o = JSONObject(String(RelayCrypto.open(keys, "pc", sent)!!))
        assertEquals("hello", o.getString("type"))
        assertEquals(1, o.getInt("v"))
        assertEquals("Google Pixel 8", o.getString("from"))
        assertEquals(22, o.getString("id").length)
        assertTrue(o.getLong("sentAt") > 0)
    }

    private fun pcAnswers(from: String) {
        val j = JSONObject().put("v", 1).put("id", "ack1").put("type", "hello-ack").put("sentAt", 1).put("from", from).toString()
        relay.boxes.getOrPut("${keys.channel}/phone") { ArrayList() } += "900" to RelayCrypto.seal(keys, "phone", j.toByteArray())
    }

    @Test fun pcConfirmationMarksPairingConfirmedAndIsAcked() {
        val p = pairedPhone(); val h = handshake(p)
        assertEquals(PairResult.WAITING_FOR_PC, h.checkAck())
        assertEquals(false, p.state()!!.confirmed)
        pcAnswers("DESKTOP-REAL")
        assertEquals(PairResult.CONFIRMED, h.checkAck())
        assertEquals(true, p.state()!!.confirmed)
        assertEquals("DESKTOP-REAL", p.state()!!.pcName)
        assertTrue("confirmation removed from the relay", relay.boxes["${keys.channel}/phone"].isNullOrEmpty())
        assertEquals("already confirmed: no more calls needed", PairResult.CONFIRMED, h.checkAck())
    }

    @Test fun garbageAndUnknownMessagesAreDroppedNotRetried() {
        val p = pairedPhone(); val h = handshake(p)
        val box = relay.boxes.getOrPut("${keys.channel}/phone") { ArrayList() }
        box += "1" to "not an envelope".toByteArray()
        box += "2" to RelayCrypto.seal(keys, "phone", """{"v":1,"id":"x","type":"future-thing"}""".toByteArray())
        box += "3" to RelayCrypto.seal(keys, "phone", "not json".toByteArray())
        assertEquals(PairResult.WAITING_FOR_PC, h.checkAck())
        assertTrue(box.isEmpty())
        assertFalse(p.state()!!.confirmed)
    }

    @Test fun relayProblemsAreReportedAsOffline() {
        val p = pairedPhone(); val h = handshake(p)
        relay.status = 503
        assertFalse(h.sendHello())
        assertEquals(PairResult.OFFLINE, h.checkAck())
        relay.stop()
        assertFalse(h.sendHello())
        assertEquals(PairResult.OFFLINE, h.checkAck())
        relay = FakeRelay() // so @After has something to stop
    }

    @Test fun notPairedDoesNothing() {
        val h = handshake(PhonePairing(MemKv(), FakeCipher()))
        assertFalse(h.sendHello())
        assertEquals(PairResult.OFFLINE, h.checkAck())
        assertTrue(relay.boxes.isEmpty())
    }

    @Test fun unpairWipesRelayChannelAndForgetsSecret() {
        val p = pairedPhone(); val h = handshake(p)
        assertTrue(h.unpair())
        assertEquals(listOf(keys.channel), relay.deletedChannels)
        assertFalse(p.isPaired())
    }

    @Test fun unpairStillForgetsLocallyWhenRelayIsUnreachable() {
        val p = pairedPhone(); val h = handshake(p)
        relay.status = 500
        assertFalse(h.unpair())
        assertFalse(p.isPaired())
    }

    @Test fun phoneNames() {
        assertEquals("Google Pixel 8", PhoneName.of("Google", "Pixel 8"))
        assertEquals("Samsung SM-S911B", PhoneName.of("samsung", "SM-S911B"))
        assertEquals("Pixel 8", PhoneName.of("Pixel", "Pixel 8"))
        assertEquals("Android phone", PhoneName.of("", ""))
    }
}
