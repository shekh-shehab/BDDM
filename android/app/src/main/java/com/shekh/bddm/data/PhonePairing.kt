package com.shekh.bddm.data

import org.json.JSONObject

/** Where the pairing is kept (SharedPreferences on the phone, a map in tests). */
interface PairingKv {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

/** Wraps the secret before it is stored (Android Keystore on the phone). [unwrap] returns null if it cannot. */
interface SecretCipher {
    fun wrap(plain: ByteArray): String
    fun unwrap(text: String): ByteArray?
}

/** Saved pairing as the settings screen sees it. The secret is not part of it. */
data class PairingState(val pcName: String, val relay: String, val pairedAt: Long, val confirmed: Boolean)

/**
 * Item 62: this phone's pairing with the PC. The secret from the QR code is stored encrypted with a key that
 * lives in the Android Keystore (see KeystoreSecretCipher). Without that key (new phone, restored backup)
 * the pairing counts as not paired.
 */
class PhonePairing(private val kv: PairingKv, private val cipher: SecretCipher, private val now: () -> Long = System::currentTimeMillis) {

    fun state(): PairingState? {
        val meta = kv.get(K_META) ?: return null
        return try {
            if (kv.get(K_SECRET) == null) return null
            val o = JSONObject(meta)
            PairingState(o.getString("pcName"), o.getString("relay"), o.optLong("pairedAt"), o.optBoolean("confirmed"))
        } catch (_: Exception) {
            null
        }
    }

    fun isPaired(): Boolean = keys() != null

    /** Keys derived from the stored secret, or null when not paired / the secret cannot be unlocked. */
    fun keys(): RelayCrypto.Keys? {
        val wrapped = kv.get(K_SECRET) ?: return null
        val secret = try { cipher.unwrap(wrapped) } catch (_: Exception) { null } ?: return clearAndNull()
        if (secret.size != RelayCrypto.SECRET_SIZE) return clearAndNull()
        return RelayCrypto.derive(secret)
    }

    private fun clearAndNull(): RelayCrypto.Keys? { clear(); return null }

    fun save(info: PairingInfo) {
        kv.put(K_SECRET, cipher.wrap(info.secret))
        writeMeta(PairingState(info.pcName, info.relay, now(), confirmed = false))
    }

    fun markConfirmed(pcName: String?) {
        val s = state() ?: return
        writeMeta(s.copy(pcName = PairingQr.cleanName(pcName, s.pcName), confirmed = true))
    }

    fun clear() {
        kv.remove(K_SECRET)
        kv.remove(K_META)
    }

    private fun writeMeta(s: PairingState) {
        kv.put(K_META, JSONObject().put("pcName", s.pcName).put("relay", s.relay)
            .put("pairedAt", s.pairedAt).put("confirmed", s.confirmed).toString())
    }

    private companion object {
        const val K_SECRET = "pairing.secret"
        const val K_META = "pairing.meta"
    }
}

/** What happened when the phone talked to the relay during pairing. */
enum class PairResult { CONFIRMED, WAITING_FOR_PC, OFFLINE }

/**
 * The conversation that confirms a pairing: the phone sends an encrypted "hello" (its name) to the PC's
 * mailbox; the PC opens it, remembers the phone and answers with a "hello-ack" (its name) in the phone's
 * mailbox. Nothing here sends links (item 64) or receives them (item 63).
 */
class PairingHandshake(
    private val pairing: PhonePairing,
    private val phoneName: String,
    private val clientFor: (relay: String, keys: RelayCrypto.Keys) -> RelayClient = { r, k -> RelayClient(r, k) },
    private val newId: () -> String = { RelayCrypto.b64(RelayCrypto.newSecret().copyOf(16)) },
    private val now: () -> Long = System::currentTimeMillis,
    /** Item 64: ids of links the PC says it added ("delivered" receipts). */
    private val onDelivered: (List<String>) -> Unit = {},
) {
    private fun client(): RelayClient? {
        val keys = pairing.keys() ?: return null
        val relay = pairing.state()?.relay ?: return null
        return clientFor(relay, keys)
    }

    /** Sends a hello to the PC. Returns false when the relay cannot be reached. */
    fun sendHello(): Boolean {
        val c = client() ?: return false
        val id = newId()
        val json = JSONObject().put("v", 1).put("id", id).put("type", "hello").put("sentAt", now())
            .put("from", PairingQr.cleanName(phoneName, "Android phone")).toString()
        return try { c.post(RelayCrypto.BOX_PC, json, id); true } catch (_: Exception) { false }
    }

    /**
     * Looks once in the phone's own mailbox: the PC's pairing confirmation ("hello-ack") and, item 64, its
     * "delivered" receipts for links. Everything read is acked (unreadable and unknown ones are dropped).
     */
    fun checkAck(): PairResult = checkInbox(skipWhenConfirmed = true)

    fun checkInbox(skipWhenConfirmed: Boolean = false): PairResult {
        if (skipWhenConfirmed && pairing.state()?.confirmed == true) return PairResult.CONFIRMED
        val c = client() ?: return PairResult.OFFLINE
        return try {
            val msgs = c.fetch(RelayCrypto.BOX_PHONE)
            var result = if (pairing.state()?.confirmed == true) PairResult.CONFIRMED else PairResult.WAITING_FOR_PC
            val delivered = ArrayList<String>()
            for (m in msgs) {
                val p = m.plain ?: continue
                val o = try { JSONObject(String(p)) } catch (_: Exception) { continue }
                when (o.optString("type")) {
                    "hello-ack" -> {
                        pairing.markConfirmed(o.optString("from"))
                        result = PairResult.CONFIRMED
                    }
                    "delivered" -> {
                        val refs = o.optJSONArray("refs")
                        if (refs != null) for (i in 0 until refs.length()) delivered += refs.optString(i)
                        // A receipt also proves the PC knows this phone.
                        if (pairing.state()?.confirmed == false) pairing.markConfirmed(o.optString("from"))
                        result = PairResult.CONFIRMED
                    }
                }
            }
            if (delivered.isNotEmpty()) onDelivered(delivered)
            c.ack(RelayCrypto.BOX_PHONE, msgs.map { it.id }) // unreadable and unknown ones are dropped too
            result
        } catch (_: Exception) {
            PairResult.OFFLINE
        }
    }

    /** Wipes the channel on the relay (best effort) and forgets the pairing on this phone. */
    fun unpair(): Boolean {
        val wiped = try { client()?.unpair(); true } catch (_: Exception) { false }
        pairing.clear()
        return wiped
    }
}
