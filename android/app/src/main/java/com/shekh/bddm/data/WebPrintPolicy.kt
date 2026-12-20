package com.shekh.bddm.data

/**
 * Item 200: when a web page's window.print() (a "Print" / "View/Print Report" button) may open
 * Android's print dialog, which also offers "Save as PDF". Pure logic, no Android classes,
 * so it can be unit-tested on the JVM.
 */
object WebPrintPolicy {
    /** A page cannot open another print dialog within this time after the last one. */
    const val COOLDOWN_MS = 1500L

    /**
     * Allowed only while the browser is on screen and the page that asked is the tab the user sees,
     * or a popup opened by that tab. [lastPrintAt] is when a page print was last allowed
     * (elapsedRealtime ms, 0 = never).
     */
    fun allow(
        browserVisible: Boolean,
        tabIsCurrent: Boolean,
        openerIsCurrent: Boolean,
        now: Long,
        lastPrintAt: Long,
    ): Boolean {
        if (!browserVisible) return false
        if (!tabIsCurrent && !openerIsCurrent) return false
        if (lastPrintAt != 0L && now - lastPrintAt < COOLDOWN_MS) return false
        return true
    }

    /** Print job name (shown in the print / Save as PDF dialog): the page title, cleaned; "page" if empty. */
    fun jobName(title: String?): String {
        val s = title.orEmpty()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(90)
            .trimEnd('.', ' ')
        return s.ifBlank { "page" }
    }
}
