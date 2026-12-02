package com.shekh.bddm.data

/**
 * Progress parsed from one yt-dlp output line (bug 110: speed and size were never shown).
 * Item 135: [fragIndex]/[fragCount] come from "(frag X/N)" on HLS/DASH downloads.
 * Item 132: [estimated] is true when yt-dlp prints "of ~ N" (a guess that changes as it goes).
 */
data class YtProgress(
    val percent: Float,
    val totalBytes: Long,
    val speedBps: Double,
    val etaSec: Long,
    val fragIndex: Int = 0,
    val fragCount: Int = 0,
    val estimated: Boolean = false,
)

object YtProgressParser {
    private val re = Regex(
        """\[download\]\s+([\d.]+)%(?:\s+of\s+(~?)\s*([\d.]+)\s*([KMGT]?i?B))?(?:\s+at\s+([\d.]+)\s*([KMGT]?i?B)/s)?(?:\s+ETA\s+([\d:]+))?"""
    )
    private val fragRe = Regex("""\(frag\s+(\d+)/(\d+)\)""")
    private val fragLineRe = Regex("""Downloading fragment\s+(\d+)\s+of\s+(\d+)""")

    fun parse(line: String): YtProgress? {
        val m = re.find(line) ?: return null
        val pct = m.groupValues[1].toFloatOrNull() ?: return null
        val estimated = m.groupValues[2] == "~"
        val total = bytes(m.groupValues[3], m.groupValues[4])
        val speed = bytes(m.groupValues[5], m.groupValues[6]).toDouble()
        val eta = etaSeconds(m.groupValues[7])
        val (fi, fc) = fragments(line) ?: (0 to 0)
        return YtProgress(pct.coerceIn(0f, 100f), total, speed, eta, fi, fc, estimated)
    }

    /** "(frag 15/120)" or "Downloading fragment 15 of 120" -> (15, 120). */
    fun fragments(line: String): Pair<Int, Int>? {
        val m = fragRe.find(line) ?: fragLineRe.find(line) ?: return null
        val i = m.groupValues[1].toIntOrNull() ?: return null
        val n = m.groupValues[2].toIntOrNull() ?: return null
        if (n <= 0 || i < 0) return null
        return i.coerceAtMost(n) to n
    }

    fun bytes(num: String, unit: String): Long {
        val n = num.toDoubleOrNull() ?: return 0
        val mul = when (unit.uppercase().replace("I", "")) {
            "B" -> 1.0
            "KB" -> 1024.0
            "MB" -> 1024.0 * 1024
            "GB" -> 1024.0 * 1024 * 1024
            "TB" -> 1024.0 * 1024 * 1024 * 1024
            else -> return 0
        }
        return (n * mul).toLong()
    }

    fun etaSeconds(s: String): Long {
        if (s.isBlank()) return -1
        var total = 0L
        for (p in s.split(':')) total = total * 60 + (p.toLongOrNull() ?: return -1)
        return total
    }
}
