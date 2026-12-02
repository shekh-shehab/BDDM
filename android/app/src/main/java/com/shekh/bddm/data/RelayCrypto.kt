package com.shekh.bddm.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Item 62: the phone's half of docs/PHONE-PC-RELAY.md (protocol v1). From the 32-byte pairing secret in
 * the QR code it derives the channel id, the relay access token and the AES-256-GCM key, exactly as the
 * PC does (HKDF-SHA256), and seals / opens message envelopes.
 */
object RelayCrypto {
    const val SECRET_SIZE = 32
    const val BOX_PC = "pc"
    const val BOX_PHONE = "phone"

    private const val SALT = "BDDM phone-PC relay v1"
    private const val INFO_CHANNEL = "bddm-relay-v1 channel"
    private const val INFO_TOKEN = "bddm-relay-v1 token"
    private const val INFO_ENC = "bddm-relay-v1 aes-256-gcm"
    private const val AAD_PREFIX = "bddm-relay-v1"

    private val enc get() = Base64.getUrlEncoder().withoutPadding()
    private val dec get() = Base64.getUrlDecoder()

    fun b64(bytes: ByteArray): String = enc.encodeToString(bytes)

    /** Decodes unpadded base64url; null for bad text. */
    fun unb64(text: String): ByteArray? = try { dec.decode(text) } catch (_: IllegalArgumentException) { null }

    /** Decodes the secret text from the QR code; null unless it is exactly 32 bytes. */
    fun decodeSecret(text: String): ByteArray? = unb64(text.trim())?.takeIf { it.size == SECRET_SIZE }

    /** Everything derived from one pairing secret. [token] and [encKey] are secrets: never log them. */
    class Keys(val channel: String, val token: String, val encKey: ByteArray) {
        override fun toString() = "Keys(channel=$channel)"
    }

    fun newSecret(): ByteArray = ByteArray(SECRET_SIZE).also { SecureRandom().nextBytes(it) }

    fun derive(secret: ByteArray): Keys {
        require(secret.size == SECRET_SIZE) { "pairing secret must be 32 bytes" }
        return Keys(
            channel = b64(hkdf(secret, INFO_CHANNEL, 16)),
            token = b64(hkdf(secret, INFO_TOKEN, 32)),
            encKey = hkdf(secret, INFO_ENC, 32),
        )
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    private fun hkdf(secret: ByteArray, info: String, len: Int): ByteArray {
        val prk = hmac(SALT.toByteArray(), secret)
        val out = ByteArray(len)
        var t = ByteArray(0)
        var pos = 0
        var i = 1
        while (pos < len) {
            t = hmac(prk, t + info.toByteArray() + byteArrayOf(i.toByte()))
            val n = minOf(t.size, len - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n
            i++
        }
        return out
    }

    private fun aad(channel: String, box: String) = "$AAD_PREFIX\u0000$channel\u0000$box".toByteArray()

    fun seal(keys: Keys, box: String, plain: ByteArray, nonce: ByteArray = ByteArray(12).also { SecureRandom().nextBytes(it) }): ByteArray {
        require(nonce.size == 12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.encKey, "AES"), GCMParameterSpec(128, nonce))
        c.updateAAD(aad(keys.channel, box))
        return byteArrayOf(1) + nonce + c.doFinal(plain)
    }

    /** Opens an envelope; null if it is malformed or fails authentication. */
    fun open(keys: Keys, box: String, env: ByteArray): ByteArray? {
        if (env.size < 1 + 12 + 16 || env[0].toInt() != 1) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.encKey, "AES"), GCMParameterSpec(128, env.copyOfRange(1, 13)))
            c.updateAAD(aad(keys.channel, box))
            c.doFinal(env, 13, env.size - 13)
        } catch (_: Exception) {
            null
        }
    }
}
