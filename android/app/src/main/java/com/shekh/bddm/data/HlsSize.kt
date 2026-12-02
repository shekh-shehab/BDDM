package com.shekh.bddm.data

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Item 132: yt-dlp guesses the size of an HLS download from the parts it has so far
 * ("of ~ 48.2MiB", then "~ 61.9MiB", ...). Showing every guess makes the size jump.
 * This keeps one shown value and only moves it when the guess changes a lot.
 */
class SizeStabilizer(
    private val minFragments: Int = 3,
    private val tolerance: Double = 0.12,
) {
    var shown: Long = 0
        private set
    private var sum = 0.0
    private var count = 0
    private var streamParts = -1

    /** Returns the size to display (0 = not known yet). */
    fun update(total: Long, estimated: Boolean, fragIndex: Int = 0, fragCount: Int = 0): Long {
        if (total <= 0) return shown
        if (!estimated) {
            shown = total
            return shown
        }
        // A new stream (for example the audio after the video) starts a new average.
        if (fragCount != streamParts) { streamParts = fragCount; sum = 0.0; count = 0 }
        // The first few parts say little about the whole stream.
        if (fragCount > 0 && fragIndex < minOf(minFragments, fragCount)) return shown
        // With parallel parts yt-dlp's guess swings both ways (16.6 -> 23.2 -> 17.8 MiB
        // on a real stream); the running average of the guesses is steady.
        sum += total
        count++
        val avg = (sum / count).toLong()
        if (shown <= 0 || abs(avg - shown).toDouble() / shown > tolerance) {
            shown = round2(avg)
        }
        return shown
    }

    companion object {
        /** Rounds to two significant digits (52,345,678 -> 52,000,000). */
        fun round2(n: Long): Long {
            if (n < 100) return n
            val digits = log10(n.toDouble()).toInt() + 1
            val unit = 10.0.pow(digits - 2)
            return ((n / unit).roundToLong() * unit).toLong()
        }
    }
}

/** Item 132/135: percent for the list. HLS parts finish out of order, so it never goes backwards. */
object VideoProgress {
    fun percent(previous: Float, reported: Float, fragCount: Int): Float {
        val r = reported.coerceIn(0f, 100f)
        return if (fragCount > 0) maxOf(previous, r) else r
    }
}
