package com.termux.x11.utils

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Pure JVM tests for [HardwareKeyWatch]: filtering physical keyboard key-downs and resetting
 * the recorded timestamp back to 0 when an external keyboard disconnects.
 */
class HardwareKeyWatchTest {
    @BeforeEach
    @AfterEach
    fun resetWatch() {
        HardwareKeyWatch.reset()
    }

    @Test
    fun `an initial physical alphabetic key-down counts`() {
        assertTrue(
            HardwareKeyWatch.counts(
                false,
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                KeyEvent.ACTION_DOWN,
                0,
            ),
        )
    }

    @Test
    fun `a keyboard cover with keyboard and dpad sources counts`() {
        val cover = InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD
        assertTrue(
            HardwareKeyWatch.counts(
                false,
                cover,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                KeyEvent.ACTION_DOWN,
                0,
            ),
        )
    }

    @Test
    fun `key-up and key-repeat events do not count`() {
        assertFalse(
            HardwareKeyWatch.counts(
                false,
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                KeyEvent.ACTION_UP,
                0,
            ),
        )
        assertFalse(
            HardwareKeyWatch.counts(
                false,
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                KeyEvent.ACTION_DOWN,
                1,
            ),
        )
    }

    @Test
    fun `virtual keyboards and non-alphabetic button devices do not count`() {
        assertFalse(
            HardwareKeyWatch.counts(
                true,
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_ALPHABETIC,
                KeyEvent.ACTION_DOWN,
                0,
            ),
        )
        assertFalse(
            HardwareKeyWatch.counts(
                false,
                InputDevice.SOURCE_KEYBOARD,
                InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC,
                KeyEvent.ACTION_DOWN,
                0,
            ),
        )
        assertFalse(
            HardwareKeyWatch.counts(
                false,
                InputDevice.SOURCE_MOUSE,
                InputDevice.KEYBOARD_TYPE_NONE,
                KeyEvent.ACTION_DOWN,
                0,
            ),
        )
    }

    @Test
    fun `reset clears a previously recorded hardware key-down timestamp`() {
        assertEquals(0L, HardwareKeyWatch.lastKeyDownUptime())

        HardwareKeyWatch.noteAt(
            false,
            InputDevice.SOURCE_KEYBOARD,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC,
            KeyEvent.ACTION_DOWN,
            0,
            123_456L,
        )
        assertEquals(123_456L, HardwareKeyWatch.lastKeyDownUptime())

        HardwareKeyWatch.reset()
        assertEquals(0L, HardwareKeyWatch.lastKeyDownUptime())
    }

    @Test
    fun `non-counting events do not overwrite the recorded timestamp`() {
        HardwareKeyWatch.noteAt(
            true,
            InputDevice.SOURCE_KEYBOARD,
            InputDevice.KEYBOARD_TYPE_ALPHABETIC,
            KeyEvent.ACTION_DOWN,
            0,
            99_000L,
        )
        assertEquals(0L, HardwareKeyWatch.lastKeyDownUptime())
    }
}
