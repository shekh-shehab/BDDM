package com.shekh.bddm.data

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Item 64: sending links to the PC, the offline outbox, retries without duplicates and delivery receipts. */
class PhoneSenderTest {
    private val secret = ByteArray(32) { (it * 7).toByte() }
    private val keys = RelayCrypto.derive(secret)
    private lateinit var relay: FakeRelay
    private var clock = 1_800_000_000_000L
    private var ids = 0

    private class MemStore : OutboxStore {
        var json: String? = null
        override fun load() = json
        override fun save(json: String) { this.json = json }
    }

    @Before fun up() { relay = FakeRelay() }
    @After fun down() { relay.stop() }

    private fun sender(paired: Boolean = true, store: MemStore = MemStore()): PhoneSender {
        val p = PhonePairing(MemKv(), FakeCipher()) { clock }
        if (paired) p.save(PairingInfo(relay.url, secret, "DESKTOP-1"))
        return PhoneSender(p, PhoneOutbox(store) { clock }, "Pixel 8", newId = { "id-${++ids}" }, now = { clock })
    }

    private fun pcBox() = relay.boxes["${keys.channel}/pc"].orEmpty()
    private fun pcPayload(i: Int) = JSONObject(String(RelayCrypto.open(keys, "pc", pcBox()[i].second)!!))

    private fun pcReceipt(vararg refs: String) {
        val j = JSONObject().put("v", 1).put("id", "r${++ids}").put("type", "delivered").put("from", "DESKTOP-1")
            .put("refs", org.json.JSONArray(refs.toList())).toString()
        relay.boxes.getOrPut("${keys.channel}/phone") { ArrayList() } += "${900 + ids}" to RelayCrypto.seal(keys, "phone", j.toByteArray())
    }

    @Test fun sendPostsAnEncryptedLinkPayload() {
        val s = sender()
        val (out, link) = s.send(" https://example.com/file.zip ", title = "Big file", referer = "https://example.com/", filename = "file.zip")
        assertEquals(SendOutcome.SENT, out)
        assertEquals(SendState.SENT, link!!.state)
        assertEquals(1, pcBox().size)
        assertFalse("relay sees only scrambled bytes", String(pcBox()[0].second).contains("example.com"))
        val o = pcPayload(0)
        assertEquals(1, o.getInt("v"))
        assertEquals("link", o.getString("type"))
        assertEquals(link.id, o.getString("id"))
        assertEquals("https://example.com/file.zip", o.getString("url"))
        assertEquals("https://example.com/", o.getString("referer"))
        assertEquals("Big file", o.getString("title"))
        assertEquals("file.zip", o.getString("filename"))
        assertEquals("Pixel 8", o.getString("from"))
        assertEquals(clock, o.getLong("sentAt"))
    }

    @Test fun magnetLinksCanBeSent() {
        assertEquals(SendOutcome.SENT, sender().send("magnet:?xt=urn:btih:abc").first)
    }

    @Test fun badLinksAndUnpairedAreRefusedLocally() {
        assertEquals(SendOutcome.BAD_LINK, sender().send("file:///sdcard/x").first)
        assertEquals(SendOutcome.BAD_LINK, sender().send("javascript:alert(1)").first)
        assertEquals(SendOutcome.BAD_LINK, sender().send("").first)
        assertEquals(SendOutcome.BAD_LINK, sender().send("https://x.example/" + "a".repeat(9000)).first)
        assertEquals(SendOutcome.NOT_PAIRED, sender(paired = false).send("https://example.com/a").first)
        assertTrue(pcBox().isEmpty())
    }

    @Test fun refererMustBeAWebLink() {
        sender().send("https://example.com/a", referer = "javascript:x")
        assertFalse(pcPayload(0).has("referer"))
    }

    @Test fun offlineLinksWaitThenFlushWithTheSameIdAndNoDuplicate() {
        val store = MemStore()
        val s = sender(store = store)
        relay.status = 503
        val (out, link) = s.send("https://example.com/a.zip")
        assertEquals(SendOutcome.QUEUED_OFFLINE, out)
        assertEquals(SendState.WAITING, link!!.state)
        relay.stop() // no network at all
        assertFalse(s.flush())
        assertEquals(SendState.WAITING, s.outbox.list().single().state)
        assertTrue(s.outbox.list().single().error.isNotBlank())

        relay = FakeRelay() // back online, but the pairing points at the old address: re-point
        val s2 = PhoneSender(PhonePairing(MemKv(), FakeCipher()).also { it.save(PairingInfo(relay.url, secret, "PC")) },
            PhoneOutbox(store) { clock }, "Pixel 8", newId = { "x" }, now = { clock })
        assertTrue(s2.flush())
        assertEquals(SendState.SENT, s2.outbox.list().single().state)
        assertEquals(link.id, pcPayload(0).getString("id"))
        // A second flush (e.g. the worker ran twice) sends nothing new.
        assertTrue(s2.flush())
        assertEquals(1, pcBox().size)
    }

    @Test fun relayRetryOfSameIdIsIdempotent() {
        val s = sender()
        val (_, link) = s.send("https://example.com/a")
        // Pretend the reply was lost: put it back in line and send again.
        s.outbox.update(link!!.id) { it.copy(state = SendState.WAITING) }
        assertTrue(s.flush())
        assertEquals("the relay keeps one copy per id", 1, pcBox().size)
    }

    @Test fun permanentRefusalIsFailedAndCanBeRetried() {
        val s = sender()
        relay.status = 413
        val (out, link) = s.send("https://example.com/a")
        assertEquals(SendOutcome.REFUSED, out)
        assertEquals(SendState.FAILED, s.outbox.list().single().state)
        relay.status = 200
        s.retry(link!!.id)
        assertTrue(s.flush())
        assertEquals(SendState.SENT, s.outbox.list().single().state)
    }

    @Test fun receiptsMarkLinksDelivered() {
        val s = sender()
        val a = s.send("https://example.com/a").second!!
        val b = s.send("https://example.com/b").second!!
        pcReceipt(a.id, "unknown-id")
        assertTrue(s.checkReceipts())
        val byId = s.outbox.list().associateBy { it.id }
        assertEquals(SendState.DELIVERED, byId[a.id]!!.state)
        assertEquals(SendState.SENT, byId[b.id]!!.state)
        assertTrue("receipts are acked", relay.boxes["${keys.channel}/phone"].isNullOrEmpty())
        assertEquals(listOf(b.id), s.outbox.awaitingDelivery().map { it.id })
    }

    @Test fun aReceiptAlsoConfirmsThePairing() {
        val p = PhonePairing(MemKv(), FakeCipher())
        p.save(PairingInfo(relay.url, secret, "DESKTOP-1"))
        val s = PhoneSender(p, PhoneOutbox(MemStore()), "Pixel 8")
        pcReceipt("x")
        s.checkReceipts()
        assertTrue(p.state()!!.confirmed)
    }

    @Test fun checkReceiptsReportsOffline() {
        val s = sender()
        relay.status = 500
        assertFalse(s.checkReceipts())
    }

    @Test fun sentLinksExpireAfter30Days() {
        val s = sender()
        s.send("https://example.com/a")
        clock += PhoneOutbox.TTL_MS + 1000
        assertTrue(s.outbox.awaitingDelivery().isEmpty())
        assertEquals(SendState.EXPIRED, s.outbox.list().single().state)
    }

    @Test fun pcPresenceComesFromRelayStatus() {
        val s = sender()
        relay.statusJson = """{"now":5,"pc":{"lastSeen":4,"online":true,"queued":2},"phone":{"lastSeen":null,"online":false,"queued":0}}"""
        val pc = s.pcStatus()!!
        assertTrue(pc.online)
        assertEquals(4L, pc.lastSeen)
        assertEquals(2, pc.queued)
        relay.status = 500
        assertNull(s.pcStatus())
    }

    @Test fun outboxKeepsUnsentLinksAndTrimsFinishedOnes() {
        val ob = PhoneOutbox(MemStore()) { clock }
        repeat(80) { ob.add(OutLink(id = "d$it", url = "https://e.x/$it", createdAt = it.toLong(), state = SendState.DELIVERED)) }
        ob.add(OutLink(id = "w", url = "https://e.x/w", createdAt = 1))
        val all = ob.list()
        assertEquals(PhoneOutbox.MAX_DONE + 1, all.size)
        assertEquals("newest first", "w", all.first().id)
        assertEquals(listOf("w"), ob.waiting().map { it.id })
    }

    @Test fun outboxSurvivesARestartAndIgnoresCorruptData() {
        val store = MemStore()
        PhoneOutbox(store).add(OutLink(id = "a", url = "https://e.x/a", createdAt = 1))
        assertEquals("a", PhoneOutbox(store).list().single().id)
        store.json = "{not json"
        assertTrue(PhoneOutbox(store).list().isEmpty())
    }

    @Test fun messagesForTheUser() {
        assertTrue(SendToPc.message(SendOutcome.SENT, "DESKTOP-1").startsWith("Sent to DESKTOP-1"))
        assertTrue(SendToPc.message(SendOutcome.QUEUED_OFFLINE, "PC").contains("back online"))
    }
}
