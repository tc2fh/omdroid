package com.termux.x11.input

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackpadPolicyTest {

    @Test
    fun `normaliseMode maps valid modes and falls back to direct touch`() {
        assertEquals(TrackpadPolicy.MODE_TRACKPAD, TrackpadPolicy.normaliseMode("1"))
        assertEquals(TrackpadPolicy.MODE_TRACKPAD, TrackpadPolicy.normaliseMode(" 1 "))
        assertEquals(TrackpadPolicy.MODE_TRACKPAD, TrackpadPolicy.normaliseMode("trackpad"))
        assertEquals(TrackpadPolicy.MODE_TRACKPAD, TrackpadPolicy.normaliseMode(" Trackpad\n"))
        assertEquals(TrackpadPolicy.MODE_SIMULATED_TOUCH, TrackpadPolicy.normaliseMode("2"))
        assertEquals(TrackpadPolicy.MODE_TOUCH, TrackpadPolicy.normaliseMode("3"))
        assertEquals(TrackpadPolicy.MODE_TOUCH, TrackpadPolicy.normaliseMode(null))
        assertEquals(TrackpadPolicy.MODE_TOUCH, TrackpadPolicy.normaliseMode(""))
        assertEquals(TrackpadPolicy.MODE_TOUCH, TrackpadPolicy.normaliseMode("unknown"))
    }

    @Test
    fun `toggleTrackpad round trips between direct touch and trackpad and switches simulated touch to trackpad`() {
        val afterFirst = TrackpadPolicy.toggleTrackpad(TrackpadPolicy.MODE_TOUCH)
        assertEquals(TrackpadPolicy.MODE_TRACKPAD, afterFirst)
        assertTrue(TrackpadPolicy.isTrackpad(afterFirst))

        val afterSecond = TrackpadPolicy.toggleTrackpad(afterFirst)
        assertEquals(TrackpadPolicy.MODE_TOUCH, afterSecond)
        assertFalse(TrackpadPolicy.isTrackpad(afterSecond))

        assertEquals(
            TrackpadPolicy.MODE_TRACKPAD,
            TrackpadPolicy.toggleTrackpad(TrackpadPolicy.MODE_SIMULATED_TOUCH),
        )
    }

    @Test
    fun `shouldWakeCursor only fires when entering trackpad mode while connected`() {
        assertTrue(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_TOUCH,
                TrackpadPolicy.MODE_TRACKPAD,
                true,
            ),
        )
        assertTrue(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_SIMULATED_TOUCH,
                TrackpadPolicy.MODE_TRACKPAD,
                true,
            ),
        )
        assertFalse(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_TOUCH,
                TrackpadPolicy.MODE_TRACKPAD,
                false,
            ),
        )
        assertFalse(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_TRACKPAD,
                TrackpadPolicy.MODE_TRACKPAD,
                true,
            ),
        )
        assertFalse(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_TRACKPAD,
                TrackpadPolicy.MODE_TOUCH,
                true,
            ),
        )
        assertFalse(
            TrackpadPolicy.shouldWakeCursor(
                TrackpadPolicy.MODE_TOUCH,
                TrackpadPolicy.MODE_TOUCH,
                true,
            ),
        )
    }

    @Test
    fun `clampSpeedFactor clamps percent to 25 through 300 and converts to multiplier`() {
        assertEquals(25, TrackpadPolicy.clampSpeedPercent(0))
        assertEquals(25, TrackpadPolicy.clampSpeedPercent(-10))
        assertEquals(100, TrackpadPolicy.clampSpeedPercent(100))
        assertEquals(300, TrackpadPolicy.clampSpeedPercent(500))

        assertEquals(0.25f, TrackpadPolicy.clampSpeedFactor(0), 1e-6f)
        assertEquals(0.25f, TrackpadPolicy.clampSpeedFactor(25), 1e-6f)
        assertEquals(1.0f, TrackpadPolicy.clampSpeedFactor(100), 1e-6f)
        assertEquals(1.5f, TrackpadPolicy.clampSpeedFactor(150), 1e-6f)
        assertEquals(3.0f, TrackpadPolicy.clampSpeedFactor(300), 1e-6f)
        assertEquals(3.0f, TrackpadPolicy.clampSpeedFactor(999), 1e-6f)
    }

    @Test
    fun `scaleDelta applies speedFactor and optional renderScale`() {
        assertEquals(10.0f, TrackpadPolicy.scaleDelta(10.0f, false, 0.5f, 1.0f), 1e-6f)
        assertEquals(15.0f, TrackpadPolicy.scaleDelta(10.0f, false, 0.5f, 1.5f), 1e-6f)
        assertEquals(5.0f, TrackpadPolicy.scaleDelta(10.0f, true, 0.5f, 1.0f), 1e-6f)
        assertEquals(7.5f, TrackpadPolicy.scaleDelta(10.0f, true, 0.5f, 1.5f), 1e-6f)
        assertEquals(-12.0f, TrackpadPolicy.scaleDelta(-6.0f, true, 2.0f, 1.0f), 1e-6f)
    }

    @Test
    fun `buttonState reflects connection, picture-in-picture, active mode, and toolbar lift`() {
        assertEquals(
            TrackpadPolicy.ButtonState(true, false, 0),
            TrackpadPolicy.buttonState(true, false, TrackpadPolicy.MODE_TOUCH, 0),
        )
        assertEquals(
            TrackpadPolicy.ButtonState(true, true, -120),
            TrackpadPolicy.buttonState(true, false, TrackpadPolicy.MODE_TRACKPAD, 120),
        )
        assertEquals(
            TrackpadPolicy.ButtonState(false, true, 0),
            TrackpadPolicy.buttonState(false, false, TrackpadPolicy.MODE_TRACKPAD, 0),
        )
        assertEquals(
            TrackpadPolicy.ButtonState(false, true, -96),
            TrackpadPolicy.buttonState(true, true, TrackpadPolicy.MODE_TRACKPAD, 96),
        )
        assertEquals(
            TrackpadPolicy.ButtonState(true, false, 0),
            TrackpadPolicy.buttonState(true, false, TrackpadPolicy.MODE_TOUCH, -10),
        )
    }
}
