package com.shekh.bddm.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Item 185: receives a file a web page sends piece by piece (base64 chunks) and appends it to a
 * temporary file, so a big file is never held in memory. Chunks must arrive in order.
 */
class BlobSink(val file: File, private val decode: (String) -> ByteArray = { java.util.Base64.getDecoder().decode(it) }) {
    private var out: FileOutputStream? = null
    private var nextSeq = 0
    var bytes = 0L
        private set

    @Synchronized
    fun write(seq: Int, base64: String) {
        if (seq != nextSeq) throw IOException("chunk out of order")
        val o = out ?: FileOutputStream(file).also { out = it }
        val data = decode(base64)
        o.write(data)
        bytes += data.size
        nextSeq++
    }

    @Synchronized
    fun close() {
        try { out?.flush() } catch (_: Exception) {}
        try { out?.close() } catch (_: Exception) {}
        out = null
    }

    @Synchronized
    fun discard() {
        close()
        try { file.delete() } catch (_: Exception) {}
    }
}
