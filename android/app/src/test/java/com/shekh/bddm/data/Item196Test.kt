package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

/** Item 196: QR scanner results in the browser. */
class Item196Test {
    private fun open(s: String) = QrResultParser.parse(s) as? QrAction.Open
    private fun text(s: String) = QrResultParser.parse(s) as? QrAction.Text

    @Test fun httpsUrlOpens() = assertEquals("https://example.com/a?b=1", open("https://example.com/a?b=1")?.url)
    @Test fun httpUrlOpens() = assertEquals("http://example.com", open("http://example.com")?.url)
    @Test fun upperCaseSchemeIsNormalised() = assertEquals("https://EXAMPLE.com/X", open("HTTPS://EXAMPLE.com/X")?.url)
    @Test fun whitespaceAroundUrlIsTrimmed() = assertEquals("https://bddm.app/x", open("  \n https://bddm.app/x \t\n")?.url)
    @Test fun urlWithPortAndFragment() = assertEquals("https://h.io:8443/p#top", open("https://h.io:8443/p#top")?.url)

    @Test fun bareDomainGetsHttps() = assertEquals("https://example.com", open("example.com")?.url)
    @Test fun bareDomainWithPath() = assertEquals("https://example.com/path?q=1", open("example.com/path?q=1")?.url)
    @Test fun wwwDomain() = assertEquals("https://www.btcl.gov.bd/pages/notices", open("www.btcl.gov.bd/pages/notices")?.url)
    @Test fun ipAddressWithPort() = assertEquals("https://192.168.0.1:8080/admin", open("192.168.0.1:8080/admin")?.url)
    @Test fun badIpIsText() = assertNotNull(text("999.1.1.1"))
    @Test fun versionNumberIsText() = assertNotNull(text("1.9.6"))
    @Test fun fileNameIsText() = assertNotNull(text("photo.jpg"))

    @Test fun javascriptIsBlocked() {
        val r = QrResultParser.parse("javascript:alert(document.cookie)")
        assertTrue(r is QrAction.Blocked)
        assertEquals("javascript", (r as QrAction.Blocked).scheme)
    }
    @Test fun javascriptWithSpacesAndCaseIsBlocked() = assertTrue(QrResultParser.parse("  JavaScript :alert(1)") is QrAction.Blocked)
    @Test fun javascriptWithTabInsideIsBlocked() = assertTrue(QrResultParser.parse("java\tscript:alert(1)") is QrAction.Blocked)
    @Test fun fileIsBlocked() = assertTrue(QrResultParser.parse("file:///sdcard/secret.txt") is QrAction.Blocked)
    @Test fun dataIsBlocked() = assertTrue(QrResultParser.parse("data:text/html,hello") is QrAction.Blocked)
    @Test fun intentIsBlocked() = assertTrue(QrResultParser.parse("intent://scan/#Intent;scheme=zxing;end") is QrAction.Blocked)
    @Test fun contentIsBlocked() = assertTrue(QrResultParser.parse("content://com.android.contacts/x") is QrAction.Blocked)

    @Test fun plainTextStaysText() {
        val t = text("Hello from BDDM")!!
        assertEquals(QrResultParser.KIND_TEXT, t.kind)
        assertEquals("Hello from BDDM", t.copyValue)
        assertNull(t.link)
    }
    @Test fun textWithLinkOffersLink() = assertEquals("https://example.com/x", text("Visit https://example.com/x now")?.link)
    @Test fun urlWithSpaceIsNotOpened() = assertNotNull(text("https://example.com/a b"))

    @Test fun wifiShowsNetworkAndCopiesPassword() {
        val t = text("WIFI:T:WPA;S:Home Net;P:pa\\;ss;;")!!
        assertEquals(QrResultParser.KIND_WIFI, t.kind)
        assertEquals("pa;ss", t.copyValue)
        assertTrue(t.text.contains("Network: Home Net"))
        assertTrue(t.text.contains("Security: WPA"))
    }
    @Test fun openWifiCopiesName() = assertEquals("Cafe", text("WIFI:T:nopass;S:Cafe;;")?.copyValue)
    @Test fun mailto() {
        val t = text("mailto:a@b.com?subject=Hi")!!
        assertEquals(QrResultParser.KIND_EMAIL, t.kind)
        assertEquals("a@b.com", t.copyValue)
    }
    @Test fun bareEmailIsNotAWebsite() = assertEquals(QrResultParser.KIND_EMAIL, text("user@example.com")?.kind)
    @Test fun phone() = assertEquals("+8801700000000", text("tel:+8801700000000")?.copyValue)
    @Test fun sms() = assertEquals(QrResultParser.KIND_SMS, text("SMSTO:+880170:hello")?.kind)
    @Test fun geo() = assertEquals(QrResultParser.KIND_LOCATION, text("geo:23.76,90.35")?.kind)
    @Test fun vcard() = assertEquals(QrResultParser.KIND_CONTACT, text("BEGIN:VCARD\nVERSION:3.0\nFN:A\nEND:VCARD")?.kind)
    @Test fun magnetIsText() = assertEquals(QrResultParser.KIND_MAGNET, text("magnet:?xt=urn:btih:abc")?.kind)

    @Test fun emptyAndBlank() {
        assertEquals(QrAction.Empty, QrResultParser.parse(""))
        assertEquals(QrAction.Empty, QrResultParser.parse("   \n"))
        assertEquals(QrAction.Empty, QrResultParser.parse(null))
    }
    @Test fun neverOpensNonWebScheme() {
        listOf("ftp://x.com/a", "market://details?id=x", "bddm://pair", "tel:1", "WIFI:S:x;;").forEach {
            assertFalse(it, QrResultParser.parse(it) is QrAction.Open)
        }
    }
}
