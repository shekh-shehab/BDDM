package com.shekh.bddm.data

import org.json.JSONObject

/** What happened when a link was handed to [PhoneSender.send]. */
enum class SendOutcome { SENT, QUEUED_OFFLINE, NOT_PAIRED, BAD_LINK, REFUSED }

/**
 * Item 64: sends links to the paired PC through the relay. Each link gets a random id, used as the relay's
 * X-BDDM-Msg-Id, so a retry after a network error never makes a second copy. Links that cannot be sent
 * now stay WAITING in the outbox; SendToPcWorker retries them when the network is back.
 */
class PhoneSender(
    private val pairing: PhonePairing,
    val outbox: PhoneOutbox,
    private val phoneName: String,
    private val clientFor: (relay: String, keys: RelayCrypto.Keys) -> RelayClient = { r, k -> RelayClient(r, k) },
    private val newId: () -> String = { RelayCrypto.b64(RelayCrypto.newSecret().copyOf(16)) },
    private val now: () -> Long = System::currentTimeMillis,
) {
    val handshake = PairingHandshake(pairing, phoneName, clientFor, newId, now, onDelivered = { outbox.markDelivered(it) })

    private fun client(): RelayClient? {
        val keys = pairing.keys() ?: return null
        val relay = pairing.state()?.relay ?: return null
        return clientFor(relay, keys)
    }

    /** Puts the link in the outbox and tries to send it at once (blocking: call off the main thread). */
    fun send(url: String, title: String = "", referer: String = "", filename: String = ""): Pair<SendOutcome, OutLink?> {
        val u = cleanLink(url) ?: return SendOutcome.BAD_LINK to null
        if (!pairing.isPaired()) return SendOutcome.NOT_PAIRED to null
        val ref = cleanLink(referer)?.takeIf { it.startsWith("http") } ?: ""
        val link = outbox.add(OutLink(id = newId(), url = u, title = title.trim().take(300), referer = ref,
            filename = filename.trim().take(255), createdAt = now()))
        val st = postOne(link)
        val out = outbox.list().firstOrNull { it.id == link.id } ?: link
        return when (st) {
            SendState.SENT -> SendOutcome.SENT
            SendState.FAILED -> SendOutcome.REFUSED
            else -> SendOutcome.QUEUED_OFFLINE
        } to out
    }

    /** Sends every WAITING link. Returns true when none is left waiting. */
    fun flush(): Boolean {
        if (!pairing.isPaired()) return true
        for (l in outbox.waiting()) {
            if (postOne(l) == SendState.WAITING) return false // still offline: stop, try later
        }
        return true
    }

    private fun postOne(l: OutLink): SendState {
        val c = client() ?: return SendState.WAITING
        val j = JSONObject().put("v", 1).put("id", l.id).put("type", "link").put("sentAt", l.createdAt)
            .put("from", PairingQr.cleanName(phoneName, "Android phone")).put("url", l.url)
        if (l.referer.isNotEmpty()) j.put("referer", l.referer)
        if (l.title.isNotEmpty()) j.put("title", l.title)
        if (l.filename.isNotEmpty()) j.put("filename", l.filename)
        return try {
            c.post(RelayCrypto.BOX_PC, j.toString(), l.id)
            outbox.update(l.id) { it.copy(state = SendState.SENT, sentAt = now(), error = "") }
            SendState.SENT
        } catch (e: RelayHttpException) {
            if (e.status == 429 || e.status >= 500) {
                outbox.update(l.id) { it.copy(error = "The relay is busy. BDDM will try again.") }
                SendState.WAITING
            } else {
                val why = when (e.code) {
                    "too_large" -> "This link is too long to send."
                    "mailbox_full" -> "Your PC has too many links waiting. Open BDDM on the PC first."
                    else -> "The relay refused this link (${e.status})."
                }
                outbox.update(l.id) { it.copy(state = SendState.FAILED, error = why) }
                SendState.FAILED
            }
        } catch (_: Exception) {
            outbox.update(l.id) { it.copy(error = "No connection. BDDM will send it when you are back online.") }
            SendState.WAITING
        }
    }

    /** Puts a FAILED or EXPIRED link back in line. */
    fun retry(id: String) = outbox.update(id) {
        if (it.state == SendState.FAILED || it.state == SendState.EXPIRED) it.copy(state = SendState.WAITING, error = "") else it
    }

    /** Reads receipts (and the pairing confirmation). Returns false when the relay could not be reached. */
    fun checkReceipts(): Boolean = handshake.checkInbox() != PairResult.OFFLINE

    /** PC presence from the relay, or null when it cannot be reached. */
    fun pcStatus(): RelayStatus.Side? = try { client()?.status()?.pc } catch (_: Exception) { null }

    companion object {
        private val WEB = Regex("""^(?i)https?://[^\s/?#]+([/?#]\S*)?$""")

        /** Web and magnet links only, up to 8 KB. */
        fun cleanLink(raw: String): String? {
            val t = raw.trim()
            if (t.isEmpty() || t.length > 8192) return null
            if (t.startsWith("magnet:?", ignoreCase = true)) return t
            return if (WEB.matches(t)) t else null
        }
    }
}
