package com.shekh.bddm.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/** A relay reply that was not 2xx. */
class RelayHttpException(val status: Int, val code: String) : Exception("relay: HTTP $status $code")

/** GET /v1/{channel}/status. */
data class RelayStatus(val now: Long, val pc: Side, val phone: Side) {
    data class Side(val lastSeen: Long?, val online: Boolean, val queued: Int)
}

/** One decrypted message from a mailbox. [plain] is null when it could not be opened (ack and drop it). */
class RelayMessage(val id: String, val plain: ByteArray?)

/** Small HTTP client for the relay (docs/PHONE-PC-RELAY.md, "HTTP API"). Blocking: call it off the main thread. */
class RelayClient(base: String, private val keys: RelayCrypto.Keys, private val timeoutMs: Int = 15_000) {
    private val base = base.trimEnd('/')

    private fun call(method: String, path: String, body: ByteArray? = null, headers: Map<String, String> = emptyMap()): ByteArray {
        val c = URL("$base/v1/${keys.channel}$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("Authorization", "Bearer ${keys.token}")
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            val bytes = stream?.use { s -> ByteArrayOutputStream().also { s.copyTo(it) }.toByteArray() } ?: ByteArray(0)
            if (status !in 200..299) {
                val code = try { JSONObject(String(bytes)).optString("error", "error") } catch (_: Exception) { "error" }
                throw RelayHttpException(status, code)
            }
            return bytes
        } finally {
            c.disconnect()
        }
    }

    /** Seals [json] and puts it in [box]. [msgId] makes a retry idempotent. */
    fun post(box: String, json: String, msgId: String) {
        val env = RelayCrypto.seal(keys, box, json.toByteArray())
        call("POST", "/$box/msgs", env, mapOf("Content-Type" to "application/octet-stream", "X-BDDM-Msg-Id" to msgId))
    }

    /** Waiting messages in [box] (this also tells the relay that this side is online). */
    fun fetch(box: String, limit: Int = 50): List<RelayMessage> {
        val o = JSONObject(String(call("GET", "/$box/msgs?limit=$limit")))
        val arr = o.optJSONArray("messages") ?: JSONArray()
        return (0 until arr.length()).map {
            val m = arr.getJSONObject(it)
            val env = RelayCrypto.unb64(m.optString("body"))
            RelayMessage(m.getString("id"), env?.let { e -> RelayCrypto.open(keys, box, e) })
        }
    }

    fun ack(box: String, ids: List<String>) {
        if (ids.isEmpty()) return
        val body = JSONObject().put("ids", JSONArray(ids)).toString().toByteArray()
        call("POST", "/$box/ack", body, mapOf("Content-Type" to "application/json"))
    }

    /** Item 64: both sides' presence. Null fields mean "never seen". */
    fun status(): RelayStatus {
        val o = JSONObject(String(call("GET", "/status")))
        fun side(name: String): RelayStatus.Side {
            val s = o.optJSONObject(name) ?: JSONObject()
            return RelayStatus.Side(
                lastSeen = if (s.isNull("lastSeen")) null else s.optLong("lastSeen"),
                online = s.optBoolean("online"), queued = s.optInt("queued"),
            )
        }
        return RelayStatus(o.optLong("now"), side("pc"), side("phone"))
    }

    /** Unpair: wipes the channel on the relay. */
    fun unpair() { call("DELETE", "") }
}
