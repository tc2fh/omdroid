package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TouchModeRuleTest {

    @Test
    fun `defaults resolve to direct touch, 100 percent speed, and tap-to-move off`() {
        assertEquals(TouchModeRule.MODE_DIRECT_TOUCH, TouchModeRule.resolveTouchMode(null))
        assertFalse(TouchModeRule.isTrackpadMode(null))
        assertEquals(100, TouchModeRule.resolveSpeedPercent(null))
        assertFalse(TouchModeRule.resolveTapToMove(false))
    }

    @Test
    fun `explicit trackpad values resolve to mode 1`() {
        assertEquals(TouchModeRule.MODE_TRACKPAD, TouchModeRule.resolveTouchMode("1"))
        assertEquals(TouchModeRule.MODE_TRACKPAD, TouchModeRule.resolveTouchMode(" 1\n"))
        assertEquals(TouchModeRule.MODE_TRACKPAD, TouchModeRule.resolveTouchMode("trackpad"))
        assertEquals(TouchModeRule.MODE_TRACKPAD, TouchModeRule.resolveTouchMode(" Trackpad "))
        assertTrue(TouchModeRule.isTrackpadMode("1"))
        assertTrue(TouchModeRule.isTrackpadMode("TRACKPAD"))
    }

    @Test
    fun `direct touch, unknown, or empty values resolve to mode 3`() {
        for (raw in listOf("3", " 3 ", "2", "direct", "", "   ", "garbage")) {
            assertEquals(TouchModeRule.MODE_DIRECT_TOUCH, TouchModeRule.resolveTouchMode(raw), "raw=$raw")
            assertFalse(TouchModeRule.isTrackpadMode(raw), "raw=$raw")
        }
    }

    @Test
    fun `speed percent parses valid numbers and clamps to bounds`() {
        assertEquals(150, TouchModeRule.resolveSpeedPercent("150"))
        assertEquals(75, TouchModeRule.resolveSpeedPercent(" 75 "))
        assertEquals(25, TouchModeRule.resolveSpeedPercent("25"))
        assertEquals(300, TouchModeRule.resolveSpeedPercent("300"))
        assertEquals(TouchModeRule.MIN_SPEED_PERCENT, TouchModeRule.resolveSpeedPercent("0"))
        assertEquals(TouchModeRule.MIN_SPEED_PERCENT, TouchModeRule.resolveSpeedPercent("-50"))
        assertEquals(TouchModeRule.MIN_SPEED_PERCENT, TouchModeRule.resolveSpeedPercent("10"))
        assertEquals(TouchModeRule.MAX_SPEED_PERCENT, TouchModeRule.resolveSpeedPercent("500"))
    }

    @Test
    fun `invalid speed percent falls back to default 100`() {
        for (raw in listOf(null, "", "   ", "bad", "100.5", "fast")) {
            assertEquals(TouchModeRule.DEFAULT_SPEED_PERCENT, TouchModeRule.resolveSpeedPercent(raw), "raw=$raw")
        }
    }

    @Test
    fun `tap to click defaults to false and preserves boolean flag`() {
        assertFalse(TouchModeRule.resolveTapToClick())
        assertFalse(TouchModeRule.resolveTapToClick(false))
        assertTrue(TouchModeRule.resolveTapToClick(true))
    }

    @Test
    fun `tap to move preserves boolean flag`() {
        assertTrue(TouchModeRule.resolveTapToMove(true))
        assertFalse(TouchModeRule.resolveTapToMove(false))
    }

    @Test
    fun `effectiveTapToMove requires both tapToClick and tapToMove`() {
        assertFalse(TouchModeRule.effectiveTapToMove(tapToClick = false, tapToMove = false))
        assertFalse(TouchModeRule.effectiveTapToMove(tapToClick = false, tapToMove = true))
        assertFalse(TouchModeRule.effectiveTapToMove(tapToClick = true, tapToMove = false))
        assertTrue(TouchModeRule.effectiveTapToMove(tapToClick = true, tapToMove = true))
    }
}
