package com.shekh.bddm.data

/**
 * Item 174: when a video in the in-app browser goes fullscreen, lock the
 * screen to landscape (either direction) without the user rotating the
 * phone. Leaving fullscreen restores the orientation that was set before.
 * Uses the same int values as ActivityInfo.SCREEN_ORIENTATION_* so this
 * can be unit tested without Android classes.
 */
object FullscreenOrientation {
    /** ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE */
    const val SENSOR_LANDSCAPE = 6
    /** ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED */
    const val UNSPECIFIED = -1

    data class Decision(
        val requestedOrientation: Int,
        /** Orientation to restore later. Unchanged if already fullscreen. */
        val savedOrientation: Int,
        val immersive: Boolean,
        val fullscreen: Boolean,
    )

    /** Enter or re-enter fullscreen. [currentRequested] is Activity.requestedOrientation. */
    fun enter(currentRequested: Int, savedOrientation: Int?, alreadyFullscreen: Boolean): Decision {
        val saved = if (alreadyFullscreen && savedOrientation != null) savedOrientation else currentRequested
        return Decision(
            requestedOrientation = SENSOR_LANDSCAPE,
            savedOrientation = saved,
            immersive = true,
            fullscreen = true,
        )
    }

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
