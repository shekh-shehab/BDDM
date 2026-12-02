package com.shekh.bddm.data

import java.net.URI
import java.net.URLDecoder

/** What the PC's QR code carries: `bddm-pair:1?r=<relay URL>&k=<secret>&n=<PC name>`. */
class PairingInfo(val relay: String, val secret: ByteArray, val pcName: String) {
    override fun toString() = "PairingInfo(relay=$relay, pcName=$pcName)" // never prints the secret
}

object PairingQr {
    const val PREFIX = "bddm-pair:1?"

    /** Parses the scanned text; null when it is not a BDDM pairing code. */
    fun parse(text: String): PairingInfo? {
        val t = text.trim()
        if (!t.startsWith(PREFIX)) return null
        val q = HashMap<String, String>()
        for (part in t.substring(PREFIX.length).split('&')) {
            val i = part.indexOf('=')
            if (i <= 0) continue
            val v = try { URLDecoder.decode(part.substring(i + 1), "UTF-8") } catch (_: Exception) { return null }
            q[part.substring(0, i)] = v
        }
        val relay = cleanRelay(q["r"] ?: return null) ?: return null
        val secret = RelayCrypto.decodeSecret(q["k"] ?: return null) ?: return null
        return PairingInfo(relay, secret, cleanName(q["n"], "your PC"))
    }

    /** The relay must be an https address (the access token travels to it). */
    fun cleanRelay(raw: String): String? {
        val u = try { URI(raw.trim()) } catch (_: Exception) { return null }
        if (u.scheme?.lowercase() != "https" || u.host.isNullOrEmpty() || u.userInfo != null) return null
        if (!u.rawQuery.isNullOrEmpty() || !u.rawFragment.isNullOrEmpty()) return null
        val port = if (u.port > 0) ":${u.port}" else ""
        return "https://${u.host.lowercase()}$port${u.rawPath.orEmpty().trimEnd('/')}"
    }

    fun cleanName(s: String?, fallback: String): String {
        val out = (s ?: "").filter { it.code >= 0x20 && it.code != 0x7f }.trim().take(40)
        return out.ifEmpty { fallback }
    }
}
