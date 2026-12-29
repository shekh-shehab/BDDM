package com.shekh.bddm.browser

import com.shekh.bddm.data.LoopbackProxyParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Item 218: lightweight loopback-only HTTP/CONNECT proxy that opens upstream TCP
 * sockets through a caller-supplied dialer (in production, bound to a specific
 * Android Network via network.getAllByName + network.socketFactory).
 *
 * Used with androidx.webkit.ProxyController so ONLY WebView traffic for fallback
 * pages uses the alternate network while Go engine downloads stay untouched.
 */
class LoopbackNetworkProxy(
    private val dial: (host: String, port: Int) -> Socket,
) {
    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null

    @Volatile
    var port: Int = -1
        private set

    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        server = ss
        port = ss.localPort
        val exec = Executors.newCachedThreadPool { r ->
            Thread(r, "bddm-net-proxy").apply { isDaemon = true }
        }
        pool = exec
        exec.execute {
            while (running.get() && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                exec.execute { handleClient(client, exec) }
            }
        }
        return port
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        port = -1
        try { server?.close() } catch (_: Exception) {}
        server = null
        try { pool?.shutdownNow() } catch (_: Exception) {}
        pool = null
    }

    private fun handleClient(client: Socket, exec: ExecutorService) {
        try {
            client.soTimeout = 30_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val requestLine = readLineCrlf(input) ?: return
            val headers = ArrayList<String>()
            while (true) {
                val line = readLineCrlf(input) ?: return
                if (line.isEmpty()) break
                headers.add(line)
                if (headers.size > 128) return
            }

            when (val parsed = LoopbackProxyParser.parseRequestLine(requestLine)) {
                is LoopbackProxyParser.ParsedRequest.Connect -> {
                    val upstream = try {
                        dial(parsed.host, parsed.port)
                    } catch (_: Exception) {
                        sendError(output, 502, "Bad Gateway")
                        return
                    }
                    try {
                        client.soTimeout = 0
                        upstream.soTimeout = 0
                        output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                        output.flush()
                        tunnel(client, input, upstream, exec)
                    } finally {
                        try { upstream.close() } catch (_: Exception) {}
                    }
                }
                is LoopbackProxyParser.ParsedRequest.PlainHttp -> {
                    val upstream = try {
                        dial(parsed.host, parsed.port)
                    } catch (_: Exception) {
                        sendError(output, 502, "Bad Gateway")
                        return
                    }
                    try {
                        client.soTimeout = 30_000
                        upstream.soTimeout = 30_000
                        val uOut = upstream.getOutputStream()
                        val sb = StringBuilder()
                        sb.append(parsed.method).append(' ').append(parsed.originPath).append(' ').append(parsed.version).append("\r\n")
                        for (h in LoopbackProxyParser.rewritePlainHttpHeaders(headers, parsed.host, parsed.port)) {
                            sb.append(h).append("\r\n")
                        }
                        sb.append("\r\n")
                        uOut.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                        uOut.flush()

                        val contentLength = headers.firstOrNull {
                            it.substringBefore(':').trim().equals("content-length", ignoreCase = true)
                        }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
                        if (contentLength > 0) {
                            copyFixed(input, uOut, contentLength)
                            uOut.flush()
                        }
                        copyStream(upstream.getInputStream(), output)
                        output.flush()
                    } finally {
                        try { upstream.close() } catch (_: Exception) {}
                    }
                }
                null -> sendError(output, 400, "Bad Request")
            }
        } catch (_: Exception) {
            // Connection closed or reset by client/upstream.
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun tunnel(client: Socket, clientIn: InputStream, upstream: Socket, exec: ExecutorService) {
        val upIn = upstream.getInputStream()
        val upOut = upstream.getOutputStream()
        val clientOut = client.getOutputStream()
        val f = exec.submit {
            try {
                copyStream(clientIn, upOut)
            } catch (_: Exception) {
            } finally {
                try { upstream.shutdownOutput() } catch (_: Exception) {}
            }
        }
        try {
            copyStream(upIn, clientOut)
        } catch (_: Exception) {
        } finally {
            try { client.shutdownOutput() } catch (_: Exception) {}
        }
        try { f.get() } catch (_: Exception) {}
    }

    private fun sendError(out: OutputStream, code: Int, reason: String) {
        try {
            val msg = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(msg.toByteArray(Charsets.ISO_8859_1))
            out.flush()
        } catch (_: Exception) {}
    }

    private fun readLineCrlf(input: InputStream): String? {
        val buf = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) {
                val bytes = buf.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, Charsets.ISO_8859_1)
            }
            if (buf.size() > 16_384) return null
            buf.write(b)
            prev = b
        }
    }

    private fun copyStream(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = src.read(buf)
            if (n <= 0) break
            dst.write(buf, 0, n)
            dst.flush()
        }
    }

    private fun copyFixed(src: InputStream, dst: OutputStream, count: Long) {
        var remaining = count
        val buf = ByteArray(16 * 1024)
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = src.read(buf, 0, toRead)
            if (n <= 0) break
            dst.write(buf, 0, n)
            remaining -= n
        }
    }
}
