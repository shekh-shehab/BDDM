package com.shekh.bddm.data

import com.shekh.bddm.browser.LoopbackNetworkProxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** Item 218: automatic Wi-Fi <-> mobile data fallback in the BDDM Android browser. */
class Item218Test {
    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/shekh/bddm/$rel"),
            File("app/src/main/java/com/shekh/bddm/$rel"),
            File("android/app/src/main/java/com/shekh/bddm/$rel"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun recognizesConnectionLevelErrorsOnly() {
        assertTrue(NetworkFallbackPolicy.isFallbackError(NetworkFallbackPolicy.ERROR_HOST_LOOKUP))
        assertTrue(NetworkFallbackPolicy.isFallbackError(NetworkFallbackPolicy.ERROR_CONNECT))
        assertTrue(NetworkFallbackPolicy.isFallbackError(NetworkFallbackPolicy.ERROR_IO))
        assertTrue(NetworkFallbackPolicy.isFallbackError(NetworkFallbackPolicy.ERROR_TIMEOUT))
        assertTrue(NetworkFallbackPolicy.isFallbackError(NetworkFallbackPolicy.ERROR_FAILED_SSL_HANDSHAKE))

        // Ordinary non-connection errors must not trigger fallback.
        assertFalse(NetworkFallbackPolicy.isFallbackError(-1))   // ERROR_UNKNOWN / user cancelled
        assertFalse(NetworkFallbackPolicy.isFallbackError(-4))   // ERROR_AUTHENTICATION
        assertFalse(NetworkFallbackPolicy.isFallbackError(-9))   // ERROR_REDIRECT_LOOP
        assertFalse(NetworkFallbackPolicy.isFallbackError(-10))  // ERROR_UNSUPPORTED_SCHEME
        assertFalse(NetworkFallbackPolicy.isFallbackError(-12))  // ERROR_BAD_URL
        assertFalse(NetworkFallbackPolicy.isFallbackError(-13))  // ERROR_FILE
        assertFalse(NetworkFallbackPolicy.isFallbackError(-14))  // ERROR_FILE_NOT_FOUND
        assertFalse(NetworkFallbackPolicy.isFallbackError(-15))  // ERROR_TOO_MANY_REQUESTS
        assertFalse(NetworkFallbackPolicy.isFallbackError(404))
    }

    @Test
    fun triggersBothDirectionsAndPreventsLoops() {
        // Wi-Fi -> Cellular
        assertEquals(
            FallbackTransport.CELLULAR,
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "https://example.com/page",
                errorCode = NetworkFallbackPolicy.ERROR_HOST_LOOKUP,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Cellular -> Wi-Fi
        assertEquals(
            FallbackTransport.WIFI,
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "https://example.com/page",
                errorCode = NetworkFallbackPolicy.ERROR_TIMEOUT,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.CELLULAR,
            ),
        )
        // Already tried for this load -> never loop
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "https://example.com/page",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = true,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Setting turned off
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = false,
                isMainFrame = true,
                url = "https://example.com/page",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Subresource error (e.g. blocked ad / tracker) must not trigger page fallback
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = false,
                url = "https://ads.example.com/script.js",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Non-http or localhost URLs must not trigger fallback
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "about:blank",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "http://127.0.0.1:8080/test",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Offline / unknown default transport
        assertNull(
            NetworkFallbackPolicy.shouldTriggerFallback(
                enabled = true,
                isMainFrame = true,
                url = "https://example.com",
                errorCode = NetworkFallbackPolicy.ERROR_CONNECT,
                alreadyTriedForLoad = false,
                defaultTransport = null,
            ),
        )
    }

    @Test
    fun hangDetectionOnlyFiresWhileUncommitted() {
        assertEquals(
            FallbackTransport.CELLULAR,
            NetworkFallbackPolicy.shouldTriggerHangFallback(
                enabled = true,
                url = "https://slow-blocked.example.org/watch",
                progress = 10,
                committedVisible = false,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Already receiving response / rendering (>= 30%)
        assertNull(
            NetworkFallbackPolicy.shouldTriggerHangFallback(
                enabled = true,
                url = "https://slow-blocked.example.org/watch",
                progress = 35,
                committedVisible = false,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Already committed visible content
        assertNull(
            NetworkFallbackPolicy.shouldTriggerHangFallback(
                enabled = true,
                url = "https://slow-blocked.example.org/watch",
                progress = 10,
                committedVisible = true,
                alreadyTriedForLoad = false,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
        // Already attempted fallback
        assertNull(
            NetworkFallbackPolicy.shouldTriggerHangFallback(
                enabled = true,
                url = "https://slow-blocked.example.org/watch",
                progress = 5,
                committedVisible = false,
                alreadyTriedForLoad = true,
                defaultTransport = FallbackTransport.WIFI,
            ),
        )
    }

    @Test
    fun normalizesHostsAndMatchesSites() {
        assertEquals("example.com", NetworkFallbackPolicy.normalizeHost("https://WWW.Example.COM/foo?bar=1"))
        assertNull(NetworkFallbackPolicy.normalizeHost("http://localhost:3000/"))
        assertNull(NetworkFallbackPolicy.normalizeHost("http://127.0.0.1/test"))
        assertEquals("example.com", NetworkFallbackPolicy.siteKey("https://m.example.com/a"))
        assertEquals("news.com.bd", NetworkFallbackPolicy.siteKey("https://epaper.news.com.bd/today"))
        assertTrue(NetworkFallbackPolicy.isSameSite("https://www.example.com/1", "https://cdn.example.com/2"))
        assertFalse(NetworkFallbackPolicy.isSameSite("https://example.com/", "https://other.org/"))
    }

    @Test
    fun hostCacheRemembersExpiresForgetsAndClears() {
        var now = 1_000L
        val cache = FallbackHostCache(ttlMs = 60_000L, nowMs = { now })
        cache.remember("https://www.blocked.example/path", FallbackTransport.CELLULAR)
        assertEquals(FallbackTransport.CELLULAR, cache.lookup("https://m.blocked.example/other"))
        assertNull(cache.lookup("https://other.example/"))

        // Expires after TTL
        now += 60_000L
        assertNull(cache.lookup("https://blocked.example/"))

        // Forget and clear
        cache.remember("https://a.example/", FallbackTransport.WIFI)
        cache.remember("https://b.example/", FallbackTransport.CELLULAR)
        cache.forget("https://a.example/sub")
        assertNull(cache.lookup("https://a.example/"))
        assertEquals(FallbackTransport.CELLULAR, cache.lookup("https://b.example/"))
        cache.clear()
        assertNull(cache.lookup("https://b.example/"))
    }

    @Test
    fun noticesAndLabelsAreEnglishAndClear() {
        assertEquals("Opened using mobile data", FallbackTransport.CELLULAR.openedNotice())
        assertEquals("Opened using Wi-Fi", FallbackTransport.WIFI.openedNotice())
        assertEquals("Using mobile data", FallbackTransport.CELLULAR.indicatorLabel())
        assertEquals("Using Wi-Fi", FallbackTransport.WIFI.indicatorLabel())
    }

    @Test
    fun proxyParserHandlesConnectAndPlainHttp() {
        val c = LoopbackProxyParser.parseRequestLine("CONNECT example.com:443 HTTP/1.1")
        assertEquals(LoopbackProxyParser.ParsedRequest.Connect("example.com", 443), c)

        val c6 = LoopbackProxyParser.parseRequestLine("CONNECT [2001:db8::1]:8443 HTTP/1.1")
        assertEquals(LoopbackProxyParser.ParsedRequest.Connect("2001:db8::1", 8443), c6)

        val p = LoopbackProxyParser.parseRequestLine("GET http://example.com:8080/hello?x=1 HTTP/1.1")
        assertEquals(
            LoopbackProxyParser.ParsedRequest.PlainHttp("GET", "example.com", 8080, "/hello?x=1", "HTTP/1.1"),
            p,
        )

        val rewritten = LoopbackProxyParser.rewritePlainHttpHeaders(
            listOf("Proxy-Connection: keep-alive", "User-Agent: BDDM", "Connection: keep-alive"),
            "example.com",
            80,
        )
        assertTrue(rewritten.contains("User-Agent: BDDM"))
        assertTrue(rewritten.contains("Host: example.com"))
        assertTrue(rewritten.contains("Connection: close"))
        assertFalse(rewritten.any { it.startsWith("Proxy-Connection", ignoreCase = true) })
    }

    @Test
    fun loopbackProxyTunnelsConnectAndForwardsPlainHttp() {
        // Spin up a local echo/HTTP mock upstream server.
        val upstream = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val upPort = upstream.localPort
        val upThread = Thread {
            try {
                while (!upstream.isClosed) {
                    val s = upstream.accept()
                    Thread {
                        try {
                            val r = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                            val first = r.readLine() ?: ""
                            if (first.startsWith("GET ")) {
                                while (true) {
                                    val h = r.readLine() ?: break
                                    if (h.isEmpty()) break
                                }
                                val body = "ok-from-alt"
                                val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                s.getOutputStream().write(resp.toByteArray(Charsets.ISO_8859_1))
                                s.getOutputStream().flush()
                            } else {
                                // Echo for CONNECT tunnel test
                                s.getOutputStream().write("ECHO:$first\n".toByteArray(Charsets.ISO_8859_1))
                                s.getOutputStream().flush()
                            }
                        } catch (_: Exception) {
                        } finally {
                            try { s.close() } catch (_: Exception) {}
                        }
                    }.start()
                }
            } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }

        val dialed = ArrayList<Pair<String, Int>>()
        val proxy = LoopbackNetworkProxy { host, port ->
            dialed.add(host to port)
            if (host == "fail.test") throw java.io.IOException("simulated fail")
            Socket("127.0.0.1", upPort)
        }
        val proxyPort = proxy.start()
        assertTrue(proxyPort > 0)
        try {
            // 1. Plain HTTP forwarding
            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write(
                    "GET http://site.test/ping HTTP/1.1\r\nHost: site.test\r\nProxy-Connection: keep-alive\r\n\r\n"
                        .toByteArray(Charsets.ISO_8859_1),
                )
                client.getOutputStream().flush()
                val text = client.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("Expected 200 OK, got: $text", text.contains("200 OK") && text.endsWith("ok-from-alt"))
            }

            // 2. HTTPS CONNECT tunnel
            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5000
                val out = client.getOutputStream()
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                out.write("CONNECT secure.test:443 HTTP/1.1\r\nHost: secure.test:443\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                val status = reader.readLine()
                assertNotNull(status)
                assertTrue("Expected 200 Connection Established, got: $status", status!!.contains("200"))
                reader.readLine() // blank line
                out.write("hello-tunnel\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                assertEquals("ECHO:hello-tunnel", reader.readLine())
            }

            // 3. Dial failure returns 502 Bad Gateway
            Socket("127.0.0.1", proxyPort).use { client ->
                client.soTimeout = 5000
                client.getOutputStream().write(
                    "CONNECT fail.test:443 HTTP/1.1\r\nHost: fail.test:443\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
                )
                client.getOutputStream().flush()
                val resp = client.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
                assertTrue("Expected 502, got: $resp", resp.startsWith("HTTP/1.1 502"))
            }

            assertTrue(dialed.contains("site.test" to 80))
            assertTrue(dialed.contains("secure.test" to 443))
            assertTrue(dialed.contains("fail.test" to 443))
        } finally {
            proxy.stop()
            try { upstream.close() } catch (_: Exception) {}
            upThread.interrupt()
        }
    }

    @Test
    fun settingsToggleAndAddressBarIndicatorExistWithoutTouchingBadge() {
        val settings = source("ui/SettingsScreen.kt")
        assertTrue(settings.contains("Auto-switch Wi-Fi and mobile data"))
        assertTrue(settings.contains("May use mobile data."))

        val browser = source("browser/BrowserActivity.kt")
        assertTrue(browser.contains("Icons.Default.SignalCellularAlt"))
        assertTrue(browser.contains("fallbackTransport.indicatorLabel()"))
    }
}
