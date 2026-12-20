package com.shekh.bddm.data

import com.shekh.bddm.browser.PrintHooks
import com.shekh.bddm.browser.BlobDownloads
import org.junit.Assert.*
import org.junit.Test

/** Item 200: page print buttons (window.print) and report PDFs opened as blob:/data: links in a new tab. */
class Item200Test {

    // ---- print policy

    @Test
    fun printAllowedOnTheVisibleTab() {
        assertTrue(WebPrintPolicy.allow(browserVisible = true, tabIsCurrent = true, openerIsCurrent = false, now = 10_000, lastPrintAt = 0))
    }

    @Test
    fun printAllowedForAPopupOfTheVisibleTab() {
        assertTrue(WebPrintPolicy.allow(browserVisible = true, tabIsCurrent = false, openerIsCurrent = true, now = 10_000, lastPrintAt = 0))
    }

    @Test
    fun printBlockedForABackgroundTab() {
        assertFalse(WebPrintPolicy.allow(browserVisible = true, tabIsCurrent = false, openerIsCurrent = false, now = 10_000, lastPrintAt = 0))
    }

    @Test
    fun printBlockedWhenBrowserIsNotOnScreen() {
        assertFalse(WebPrintPolicy.allow(browserVisible = false, tabIsCurrent = true, openerIsCurrent = false, now = 10_000, lastPrintAt = 0))
    }

    @Test
    fun cooldownStopsRepeatedPrintDialogs() {
        val last = 10_000L
        assertFalse(WebPrintPolicy.allow(true, true, false, last + 1, last))
        assertFalse(WebPrintPolicy.allow(true, true, false, last + WebPrintPolicy.COOLDOWN_MS - 1, last))
        assertTrue(WebPrintPolicy.allow(true, true, false, last + WebPrintPolicy.COOLDOWN_MS, last))
        assertEquals(1500L, WebPrintPolicy.COOLDOWN_MS)
    }

    @Test
    fun jobNameIsCleaned() {
        assertEquals("Lab Report 12", WebPrintPolicy.jobName("Lab Report 12"))
        assertEquals("a b c", WebPrintPolicy.jobName("a/b\\c"))
        assertEquals("x y", WebPrintPolicy.jobName("  x \n\t y  "))
        assertEquals("page", WebPrintPolicy.jobName(null))
        assertEquals("page", WebPrintPolicy.jobName("   "))
        assertEquals("page", WebPrintPolicy.jobName("///"))
        assertTrue(WebPrintPolicy.jobName("t".repeat(300)).length <= 90)
        assertFalse(WebPrintPolicy.jobName("Report.").endsWith("."))
    }

    // ---- print hook script

    @Test
    fun printHookReplacesWindowPrintAndUsesItsOwnBridge() {
        val js = PrintHooks.HOOK_JS
        assertEquals("BDDMPrint", PrintHooks.BRIDGE_NAME)
        assertTrue(js.contains("window, 'print'"))
        assertTrue(js.contains("BDDMPrint.print("))
        assertTrue(js.contains("__bddmPrintHook"))
        // Popup print goes to the popup's bridge.
        assertTrue(js.contains("w.BDDMPrint.print("))
    }

    // ---- data: files opened as the main document

    @Test
    fun dataMimeIsRead() {
        assertEquals("application/pdf", PageFiles.dataMime("data:application/pdf;base64,JVBERi0="))
        assertEquals("application/pdf", PageFiles.dataMime("DATA:Application/PDF,abc"))
        assertEquals("", PageFiles.dataMime("data:,hello"))
        assertEquals("", PageFiles.dataMime("https://example.com/a.pdf"))
        assertEquals("", PageFiles.dataMime(null))
    }

    @Test
    fun dataPdfAndOfficeFilesAreSaved() {
        assertTrue(PageFiles.isDataFile("data:application/pdf;base64,JVBERi0="))
        assertTrue(PageFiles.isDataFile("data:application/octet-stream;base64,AAAA"))
        assertTrue(PageFiles.isDataFile("data:application/vnd.openxmlformats-officedocument.wordprocessingml.document;base64,AAAA"))
    }

    @Test
    fun dataPagesAndMediaAreLeftAlone() {
        assertFalse(PageFiles.isDataFile("data:text/html,<h1>hi</h1>"))
        assertFalse(PageFiles.isDataFile("data:application/xhtml+xml,<html/>"))
        assertFalse(PageFiles.isDataFile("data:image/png;base64,AAAA"))
        assertFalse(PageFiles.isDataFile("data:text/plain,hello"))
        assertFalse(PageFiles.isDataFile("data:,hello"))
        assertFalse(PageFiles.isDataFile("blob:https://example.com/1234"))
        assertFalse(PageFiles.isDataFile(null))
    }

    @Test
    fun htmlBlobsArePagesOtherBlobsAreFiles() {
        assertFalse(PageFiles.isFileMime("text/html"))
        assertFalse(PageFiles.isFileMime("application/xhtml+xml; charset=utf-8"))
        assertTrue(PageFiles.isFileMime("application/pdf"))
        assertTrue(PageFiles.isFileMime(""))
        assertTrue(PageFiles.isFileMime(null))
    }

    @Test
    fun pageFileNameBecomesDispositionAndKeepsItem185Naming() {
        assertEquals("attachment; filename=\"report.pdf\"", PageFiles.dispositionFor("report.pdf"))
        assertNull(PageFiles.dispositionFor(null))
        assertNull(PageFiles.dispositionFor("  "))
        assertEquals("report.pdf", BlobDownload.fileName(null, PageFiles.dispositionFor("report.pdf"), "application/pdf"))
        assertEquals("download.pdf", BlobDownload.fileName(null, PageFiles.dispositionFor(null), "application/pdf"))
        assertEquals("a_b.pdf", BlobDownload.fileName(null, PageFiles.dispositionFor("a\"b.pdf"), "application/pdf"))
    }

    // ---- blob hook script

    @Test
    fun blobHookCatchesWindowOpenAndBlankLinksButKeepsDownloadLinks() {
        val js = BlobDownloads.HOOK_JS
        assertTrue(js.contains("window.open = function(url)"))
        assertTrue(js.contains("BDDMBlob.opened("))
        assertTrue(js.contains("tg !== '_blank'"))
        assertTrue(js.contains("n.hasAttribute('download')) return;"))
        assertTrue(js.contains("'text/html'"))
        // Item 185 reader is still there.
        assertTrue(js.contains("window.__bddmBlobGet = function(url, token)"))
    }
}
