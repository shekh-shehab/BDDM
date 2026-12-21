package com.shekh.bddm.data

import com.shekh.bddm.data.FullscreenOrientation.Shape
import org.junit.Assert.*
import org.junit.Test

class Item203Test {

    private val unspecified = FullscreenOrientation.UNSPECIFIED
    private val portrait = FullscreenOrientation.PORTRAIT
    private val sensorPortrait = FullscreenOrientation.SENSOR_PORTRAIT
    private val landscape = FullscreenOrientation.SENSOR_LANDSCAPE

    @Test
    fun verticalVideosArePortrait() {
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.shapeOf(1080, 1920)) // 9:16
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.shapeOf(576, 1024))
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.shapeOf(1080, 1350)) // 4:5
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.shapeOf(720, 1280))
    }

    @Test
    fun wideAndSquareVideosAreLandscape() {
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.shapeOf(1920, 1080)) // 16:9
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.shapeOf(1280, 720))
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.shapeOf(1080, 1080)) // 1:1
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.shapeOf(640, 480))
    }

    @Test
    fun zeroOrNegativeSizesAreUnknown() {
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.shapeOf(0, 0))
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.shapeOf(0, 1920))
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.shapeOf(1080, 0))
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.shapeOf(-1, 5))
    }

    @Test
    fun parsesPageReports() {
        assertEquals(576 to 1024, FullscreenOrientation.parseSize("\"576x1024\""))
        assertEquals(576 to 1024, FullscreenOrientation.parseSize("576x1024"))
        assertEquals(1920 to 1080, FullscreenOrientation.parseSize("\"1920x1080|fs\""))
        assertEquals(1080 to 1350, FullscreenOrientation.parseSize("1080X1350"))
        assertNull(FullscreenOrientation.parseSize("\"\""))
        assertNull(FullscreenOrientation.parseSize("null"))
        assertNull(FullscreenOrientation.parseSize(null))
        assertNull(FullscreenOrientation.parseSize("0x0"))
        assertNull(FullscreenOrientation.parseSize("abc"))
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.shapeOf("\"576x1024\""))
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.shapeOf("\"1080x1080\""))
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.shapeOf("\"\""))
    }

    @Test
    fun bestShapeSkipsUnknownReports() {
        assertEquals(Shape.PORTRAIT, FullscreenOrientation.bestShape("\"\"", "576x1024", "1920x1080"))
        assertEquals(Shape.LANDSCAPE, FullscreenOrientation.bestShape("1920x1080", "576x1024"))
        assertEquals(Shape.UNKNOWN, FullscreenOrientation.bestShape(null, "\"\"", "0x10"))
    }

    @Test
    fun portraitVideoEntersPortraitFullscreenWithoutTurning() {
        val d = FullscreenOrientation.enter(unspecified, null, alreadyFullscreen = false, shape = Shape.PORTRAIT)
        assertEquals(portrait, d.requestedOrientation)
        assertEquals(unspecified, d.savedOrientation)
        assertTrue(d.immersive)
        assertTrue(d.fullscreen)
        assertFalse(d.waitingForSize)
    }

    @Test
    fun portraitVideoKeepsAnExplicitSensorPortraitLock() {
        val d = FullscreenOrientation.enter(sensorPortrait, null, alreadyFullscreen = false, shape = Shape.PORTRAIT)
        assertEquals(sensorPortrait, d.requestedOrientation)
        assertEquals(sensorPortrait, d.savedOrientation)
    }

    @Test
    fun landscapeVideoKeepsItem174LandscapeLock() {
        val d = FullscreenOrientation.enter(unspecified, null, alreadyFullscreen = false, shape = Shape.LANDSCAPE)
        assertEquals(landscape, d.requestedOrientation)
        assertTrue(d.immersive)
        assertFalse(d.waitingForSize)
        val legacy = FullscreenOrientation.enter(unspecified, null, alreadyFullscreen = false)
        assertEquals(landscape, legacy.requestedOrientation)
    }

    @Test
    fun unknownSizeDoesNotTurnTheScreenAndWaits() {
        val d = FullscreenOrientation.enter(unspecified, null, alreadyFullscreen = false, shape = Shape.UNKNOWN)
        assertEquals(unspecified, d.requestedOrientation)
        assertEquals(unspecified, d.savedOrientation)
        assertTrue(d.immersive)
        assertTrue(d.waitingForSize)
        val fromPortraitLock = FullscreenOrientation.enter(portrait, null, alreadyFullscreen = false, shape = Shape.UNKNOWN)
        assertEquals(portrait, fromPortraitLock.requestedOrientation)
    }

    @Test
    fun asyncPortraitReportUpgradesToPortrait() {
        val entered = FullscreenOrientation.enter(unspecified, null, false, Shape.UNKNOWN)
        val next = FullscreenOrientation.onSizeKnown(Shape.PORTRAIT, entered.savedOrientation, entered.requestedOrientation, timedOut = false)
        assertEquals(portrait, next)
    }

    @Test
    fun asyncLandscapeReportGoesToLandscape() {
        val entered = FullscreenOrientation.enter(unspecified, null, false, Shape.UNKNOWN)
        val next = FullscreenOrientation.onSizeKnown(Shape.LANDSCAPE, entered.savedOrientation, entered.requestedOrientation, timedOut = false)
        assertEquals(landscape, next)
    }

    @Test
    fun timeoutWithUnknownSizeFallsBackToLandscape() {
        val entered = FullscreenOrientation.enter(unspecified, null, false, Shape.UNKNOWN)
        assertNull(FullscreenOrientation.onSizeKnown(Shape.UNKNOWN, entered.savedOrientation, entered.requestedOrientation, timedOut = false))
        assertEquals(landscape, FullscreenOrientation.onSizeKnown(Shape.UNKNOWN, entered.savedOrientation, entered.requestedOrientation, timedOut = true))
    }

    @Test
    fun latePortraitReportAfterTimeoutCorrectsLandscape() {
        // The wait ran out and landscape was applied; a later report says the video is vertical.
        assertEquals(portrait, FullscreenOrientation.onSizeKnown(Shape.PORTRAIT, unspecified, landscape, timedOut = false))
    }

    @Test
    fun noChangeWhenAlreadyInTheRightOrientation() {
        assertNull(FullscreenOrientation.onSizeKnown(Shape.PORTRAIT, unspecified, portrait, timedOut = false))
        assertNull(FullscreenOrientation.onSizeKnown(Shape.LANDSCAPE, unspecified, landscape, timedOut = false))
        assertNull(FullscreenOrientation.onSizeKnown(Shape.UNKNOWN, unspecified, landscape, timedOut = true))
    }

    @Test
    fun asyncReportKeepsSensorPortraitWhenThatWasSaved() {
        assertEquals(sensorPortrait, FullscreenOrientation.onSizeKnown(Shape.PORTRAIT, sensorPortrait, unspecified, timedOut = false))
    }

    @Test
    fun reenteringFullscreenKeepsOriginalSavedOrientation() {
        val first = FullscreenOrientation.enter(portrait, null, false, Shape.PORTRAIT)
        val again = FullscreenOrientation.enter(first.requestedOrientation, first.savedOrientation, alreadyFullscreen = true, shape = Shape.LANDSCAPE)
        assertEquals(landscape, again.requestedOrientation)
        assertEquals(portrait, again.savedOrientation)
        val unknownAgain = FullscreenOrientation.enter(first.requestedOrientation, first.savedOrientation, alreadyFullscreen = true, shape = Shape.UNKNOWN)
        assertEquals(portrait, unknownAgain.requestedOrientation)
        assertEquals(portrait, unknownAgain.savedOrientation)
        assertTrue(unknownAgain.waitingForSize)
    }

    @Test
    fun exitingPortraitFullscreenRestoresTheSavedOrientation() {
        val entered = FullscreenOrientation.enter(unspecified, null, false, Shape.PORTRAIT)
        val left = FullscreenOrientation.exit(entered.savedOrientation)
        assertEquals(unspecified, left.requestedOrientation)
        assertFalse(left.immersive)
        assertFalse(left.fullscreen)
        val locked = FullscreenOrientation.enter(portrait, null, false, Shape.PORTRAIT)
        assertEquals(portrait, FullscreenOrientation.exit(locked.savedOrientation).requestedOrientation)
    }

    @Test
    fun leavingAndEnteringAgainStartsFresh() {
        val first = FullscreenOrientation.enter(unspecified, null, false, Shape.PORTRAIT)
        FullscreenOrientation.exit(first.savedOrientation)
        val second = FullscreenOrientation.enter(unspecified, null, false, Shape.LANDSCAPE)
        assertEquals(landscape, second.requestedOrientation)
        assertEquals(unspecified, second.savedOrientation)
        val third = FullscreenOrientation.enter(unspecified, null, false, Shape.PORTRAIT)
        assertEquals(portrait, third.requestedOrientation)
    }
}
