package com.shekh.bddm.data

/**
 * Item 122: the one-line text of the ongoing download notification,
 * e.g. "24% · 12.3 MB / 52.1 MB · 2.1 MB/s · 20s left". Pure so it can be unit tested.
 */
object NotifySummary {
    data class Item(
        val name: String,
        val done: Long,
        val size: Long,
        val speed: Double,
        val percent: Float = -1f,
        val message: String = "",
        val sizeEstimated: Boolean = false,
        val part: Int = 0,
        val parts: Int = 0,
        val mergePercent: Float = -1f, // item 180
    )

    data class Result(val title: String, val text: String, val percent: Int)

    fun sizeText(done: Long, size: Long, estimated: Boolean = false): String =
        if (size > 0) "${formatBytes(done.coerceIn(0, size))} / ${if (estimated) "~" else ""}${formatBytes(size)}"
        else if (done > 0) formatBytes(done) else ""

    fun build(items: List<Item>, queued: Int, waitReason: String = ""): Result {
        val count = items.size
        val speed = items.sumOf { it.speed }
        val sized = items.filter { it.size > 0 }
        val total = sized.sumOf { it.size }
        val done = sized.sumOf { it.done.coerceIn(0, it.size) }
        val pct = when {
            total > 0 -> ((done * 100) / total).toInt()
            count == 1 && items[0].percent > 0f -> items[0].percent.toInt()
            else -> -1
        }
        val title = when {
            count == 1 -> items[0].name.ifBlank { "Downloading" }
            count > 1 -> "Downloading $count files"
            else -> if (queued > 0) "$queued queued" else "Preparing…"
        }
        // Item 178: while every active item is joining/remuxing, show only that status (no percent).
        if (items.isNotEmpty() && items.all { MergeStatus.isMerging(it.message) }) {
            // Item 180: one merging video whose merge progress is known shows it.
            val mp = if (count == 1 && items[0].mergePercent >= 0f) items[0].mergePercent.toInt() else -1
            val mergeText = buildString {
                append(MergeStatus.MERGING)
                if (mp >= 0) append(" $mp%")
                if (queued > 0) append(" · $queued queued")
            }
            return Result(title, mergeText, mp)
        }
        val text = buildString {
            fun sep() { if (isNotEmpty()) append(" · ") }
            if (pct >= 0) append("$pct%")
            val sizeLine = when {
                total > 0 -> sizeText(done, total, sized.any { it.sizeEstimated })
                count == 1 && items[0].done > 0 -> formatBytes(items[0].done)
                else -> ""
            }
            if (sizeLine.isNotEmpty()) { sep(); append(sizeLine) }
            if (count == 1 && items[0].parts > 0) { sep(); append("Part ${items[0].part} of ${items[0].parts}") }
            if (speed > 0) { sep(); append(formatSpeed(speed)) }
            if (total > 0 && speed > 0) {
                val eta = ((total - done) / speed).toLong()
                if (eta > 0) { sep(); append(formatEta(eta)).append(" left") }
            }
            if (queued > 0 && count > 0) { sep(); append("$queued queued") }
            if (isEmpty()) append(items.firstOrNull()?.message?.ifBlank { null } ?: waitReason.ifBlank { "Connecting…" })
        }
        return Result(title, text, pct)
    }
}
