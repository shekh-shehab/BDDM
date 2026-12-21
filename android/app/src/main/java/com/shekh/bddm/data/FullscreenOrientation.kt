package com.shekh.bddm.data

/**
 * Item 174: when a video in the in-app browser goes fullscreen, lock the
 * screen to landscape (either direction) without the user rotating the
 * phone. Leaving fullscreen restores the orientation that was set before.
 * Item 203: a vertical video (9:16, 4:5, ...) stays in portrait fullscreen
 * instead of being turned to landscape.
 * Uses the same int values as ActivityInfo.SCREEN_ORIENTATION_* so this
 * can be unit tested without Android classes.
 */
object FullscreenOrientation {
    /** ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE */
    const val SENSOR_LANDSCAPE = 6
    /** ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED */
    const val UNSPECIFIED = -1
    /** ActivityInfo.SCREEN_ORIENTATION_PORTRAIT */
    const val PORTRAIT = 1
    /** ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT */
    const val SENSOR_PORTRAIT = 7

    /** Item 203: how long fullscreen waits for the page to report the video size before the old landscape lock. */
    const val SIZE_WAIT_MS = 700L

    enum class Shape { PORTRAIT, LANDSCAPE, UNKNOWN }

    data class Decision(
        val requestedOrientation: Int,
        /** Orientation to restore later. Unchanged if already fullscreen. */
        val savedOrientation: Int,
        val immersive: Boolean,
        val fullscreen: Boolean,
        /** Item 203: true when the orientation is left as it is until the video size is known. */
        val waitingForSize: Boolean = false,
    )

    /** Portrait when the video is taller than it is wide. Zero or negative sizes are unknown. */
    fun shapeOf(videoWidth: Int, videoHeight: Int): Shape = when {
        videoWidth <= 0 || videoHeight <= 0 -> Shape.UNKNOWN
        videoHeight > videoWidth -> Shape.PORTRAIT
        else -> Shape.LANDSCAPE
    }

    /**
     * Parses a size report from the page: "WxH" (optionally followed by "|source").
     * Returns null when there is no usable size.
     */
    fun parseSize(report: String?): Pair<Int, Int>? {
        if (report == null) return null
        var s = report.trim()
        if (s.length >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length - 1)
        s = s.substringBefore('|').trim()
        val parts = s.split('x', 'X')
        if (parts.size != 2) return null
        val w = parts[0].trim().toIntOrNull() ?: return null
        val h = parts[1].trim().toIntOrNull() ?: return null
        if (w <= 0 || h <= 0) return null
        return w to h
    }

    fun shapeOf(report: String?): Shape {
        val size = parseSize(report) ?: return Shape.UNKNOWN
        return shapeOf(size.first, size.second)
    }

    /** First usable shape among several reports (most trustworthy first); UNKNOWN if none is usable. */
    fun bestShape(vararg reports: String?): Shape {
        for (r in reports) {
            val s = shapeOf(r)
            if (s != Shape.UNKNOWN) return s
        }
        return Shape.UNKNOWN
    }

    /**
     * Enter or re-enter fullscreen. [currentRequested] is Activity.requestedOrientation.
     * [shape] is what is known about the video when fullscreen starts.
     */
    fun enter(
        currentRequested: Int,
        savedOrientation: Int?,
        alreadyFullscreen: Boolean,
        shape: Shape = Shape.LANDSCAPE,
    ): Decision {
        val saved = if (alreadyFullscreen && savedOrientation != null) savedOrientation else currentRequested
        val (target, waiting) = when (shape) {
            Shape.PORTRAIT -> portraitLock(saved) to false
            Shape.LANDSCAPE -> SENSOR_LANDSCAPE to false
            // Unknown: do not turn the screen yet, so a vertical video never flashes to landscape.
            Shape.UNKNOWN -> (if (alreadyFullscreen) currentRequested else saved) to true
        }
        return Decision(
            requestedOrientation = target,
            savedOrientation = saved,
            immersive = true,
            fullscreen = true,
            waitingForSize = waiting,
        )
    }

    /**
     * Item 203: the video size became known (or the wait ran out) while fullscreen is showing.
     * Returns the orientation to apply, or null when nothing should change.
     */
    fun onSizeKnown(shape: Shape, savedOrientation: Int?, currentRequested: Int, timedOut: Boolean): Int? {
        val target = when (shape) {
            Shape.PORTRAIT -> portraitLock(savedOrientation)
            Shape.LANDSCAPE -> SENSOR_LANDSCAPE
            Shape.UNKNOWN -> if (timedOut) SENSOR_LANDSCAPE else return null
        }
        return if (target == currentRequested) null else target
    }

    /** Keep an explicit portrait lock the user already had; otherwise a plain portrait lock. */
    private fun portraitLock(savedOrientation: Int?): Int =
        if (savedOrientation == SENSOR_PORTRAIT) SENSOR_PORTRAIT else PORTRAIT

    /** Leave fullscreen and restore the orientation saved on enter. */
    fun exit(savedOrientation: Int?): Decision {
        val restore = savedOrientation ?: UNSPECIFIED
        return Decision(
            requestedOrientation = restore,
            savedOrientation = restore,
            immersive = false,
            fullscreen = false,
        )
    }
}
