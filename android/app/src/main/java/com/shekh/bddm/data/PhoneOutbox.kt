package com.shekh.bddm.data

import org.json.JSONArray
import org.json.JSONObject

/** Item 64: where one link sent to the PC is. */
enum class SendState { WAITING, SENT, DELIVERED, FAILED, EXPIRED }

data class OutLink(
    val id: String,
    val url: String,
    val title: String = "",
    val referer: String = "",
    val filename: String = "",
    val createdAt: Long,
    val state: SendState = SendState.WAITING,
    val sentAt: Long = 0,
    val deliveredAt: Long = 0,
    val error: String = "",
)

/** Where the outbox list is kept (SharedPreferences on the phone, memory in tests). */
interface OutboxStore {
    fun load(): String?
    fun save(json: String)
}

/**
 * Item 64: links sent to the PC, newest first. WAITING = not on the relay yet (no connection), SENT = the
 * relay holds it for the PC (up to 30 days), DELIVERED = the PC added it, FAILED = the relay refused it,
 * EXPIRED = the PC did not pick it up within 30 days.
 */
class PhoneOutbox(private val store: OutboxStore, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Any()

    fun list(): List<OutLink> = synchronized(lock) { read() }

    fun add(link: OutLink): OutLink = synchronized(lock) {
        write(listOf(link) + read().filter { it.id != link.id })
        link
    }

    fun update(id: String, f: (OutLink) -> OutLink) = synchronized(lock) {
        write(read().map { if (it.id == id) f(it) else it })
    }

    fun markDelivered(ids: Collection<String>) = synchronized(lock) {
        if (ids.isEmpty()) return@synchronized
        val t = now()
        write(read().map { if (it.id in ids && it.state != SendState.DELIVERED) it.copy(state = SendState.DELIVERED, deliveredAt = t, error = "") else it })
    }

    fun waiting(): List<OutLink> = list().filter { it.state == SendState.WAITING }.reversed() // oldest first

    /** Sent links the PC has not confirmed yet; ones older than the relay's 30 days become EXPIRED. */
    fun awaitingDelivery(): List<OutLink> = synchronized(lock) {
        val cut = now() - TTL_MS
        val all = read()
        if (all.any { it.state == SendState.SENT && it.sentAt in 1 until cut }) {
            write(all.map { if (it.state == SendState.SENT && it.sentAt in 1 until cut) it.copy(state = SendState.EXPIRED) else it })
        }
        read().filter { it.state == SendState.SENT }
    }

    fun clear() = synchronized(lock) { write(emptyList()) }

    private fun read(): List<OutLink> {
        val raw = store.load() ?: return emptyList()
        return try {
            val a = JSONArray(raw)
            (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                val st = try { SendState.valueOf(o.optString("state")) } catch (_: Exception) { return@mapNotNull null }
                OutLink(
                    id = o.getString("id"), url = o.getString("url"), title = o.optString("title"),
                    referer = o.optString("referer"), filename = o.optString("filename"),
                    createdAt = o.optLong("createdAt"), state = st, sentAt = o.optLong("sentAt"),
                    deliveredAt = o.optLong("deliveredAt"), error = o.optString("error"),
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(items: List<OutLink>) {
        // Never drop links that still have to be sent; keep the newest finished ones.
        val keep = items.filter { it.state == SendState.WAITING || it.state == SendState.SENT } +
            items.filter { it.state != SendState.WAITING && it.state != SendState.SENT }.take(MAX_DONE)
        val ordered = items.filter { it in keep }
        val a = JSONArray()
        for (l in ordered) {
            a.put(JSONObject().put("id", l.id).put("url", l.url).put("title", l.title).put("referer", l.referer)
                .put("filename", l.filename).put("createdAt", l.createdAt).put("state", l.state.name)
                .put("sentAt", l.sentAt).put("deliveredAt", l.deliveredAt).put("error", l.error))
        }
        store.save(a.toString())
    }

    companion object {
        const val TTL_MS = 30L * 24 * 3600 * 1000
        const val MAX_DONE = 50
    }
}
