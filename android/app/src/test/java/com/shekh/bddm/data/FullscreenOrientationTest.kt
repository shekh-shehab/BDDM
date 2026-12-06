package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class FullscreenOrientationTest {

    /** ActivityInfo.SCREEN_ORIENTATION_PORTRAIT */
    private val portrait = 1

    @Test
    fun enterLocksToSensorLandscapeAndSavesTheCurrentOrientation() {
        val d = FullscreenOrientation.enter(
            currentRequested = FullscreenOrientation.UNSPECIFIED,
            savedOrientation = null,
            alreadyFullscreen = false,
        )
        assertEquals(FullscreenOrientation.SENSOR_LANDSCAPE, d.requestedOrientation)
        assertEquals(FullscreenOrientation.UNSPECIFIED, d.savedOrientation)
        assertTrue(d.immersive)
        assertTrue(d.fullscreen)
    }

    @Test
    fun enterFromPortraitSavesPortrait() {
        val d = FullscreenOrientation.enter(portrait, savedOrientation = null, alreadyFullscreen = false)
        assertEquals(FullscreenOrientation.SENSOR_LANDSCAPE, d.requestedOrientation)
        assertEquals(portrait, d.savedOrientation)
        assertTrue(d.immersive)
    }

    @Test
    fun reenterKeepsTheOriginalSavedOrientation() {
        val first = FullscreenOrientation.enter(portrait, null, alreadyFullscreen = false)
        val again = FullscreenOrientation.enter(
            currentRequested = FullscreenOrientation.SENSOR_LANDSCAPE,
            savedOrientation = first.savedOrientation,
            alreadyFullscreen = true,
        )
        assertEquals(FullscreenOrientation.SENSOR_LANDSCAPE, again.requestedOrientation)
        assertEquals(portrait, again.savedOrientation)
        assertTrue(again.immersive)
        assertTrue(again.fullscreen)
    }

    @Test
    fun exitRestoresTheSavedOrientationAndLeavesImmersive() {
        val d = FullscreenOrientation.exit(portrait)
        assertEquals(portrait, d.requestedOrientation)
        assertEquals(portrait, d.savedOrientation)
        assertFalse(d.immersive)
        assertFalse(d.fullscreen)
    }

    @Test
    fun exitWithNothingSavedGoesBackToUnspecified() {
        val d = FullscreenOrientation.exit(null)
        assertEquals(FullscreenOrientation.UNSPECIFIED, d.requestedOrientation)
        assertFalse(d.immersive)
        assertFalse(d.fullscreen)
    }

    @Test
    fun exitRestoresUnspecifiedWhenThatWasSavedOnEnter() {
        val entered = FullscreenOrientation.enter(
            currentRequested = FullscreenOrientation.UNSPECIFIED,
            savedOrientation = null,
            alreadyFullscreen = false,
        )
        val left = FullscreenOrientation.exit(entered.savedOrientation)
        assertEquals(FullscreenOrientation.UNSPECIFIED, left.requestedOrientation)
        assertFalse(left.immersive)
    }
}
