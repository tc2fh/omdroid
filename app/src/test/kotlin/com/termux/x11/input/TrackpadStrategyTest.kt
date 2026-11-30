package com.termux.x11.input

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackpadStrategyTest {

    private data class MouseEventRecord(
        val x: Float,
        val y: Float,
        val button: Int,
        val down: Boolean,
        val relative: Boolean,
    )

    private data class WheelEventRecord(
        val deltaX: Float,
        val deltaY: Float,
    )

    private class RecordingInputStub : InputStub {
        val mouseEvents = mutableListOf<MouseEventRecord>()
        val wheelEvents = mutableListOf<WheelEventRecord>()

        override fun sendMouseEvent(x: Float, y: Float, whichButton: Int, buttonDown: Boolean, relative: Boolean) {
            mouseEvents += MouseEventRecord(x, y, whichButton, buttonDown, relative)
        }

        override fun sendMouseWheelEvent(deltaX: Float, deltaY: Float) {
            wheelEvents += WheelEventRecord(deltaX, deltaY)
        }

        override fun sendKeyEvent(scanCode: Int, keyCode: Int, keyDown: Boolean): Boolean = true

        override fun sendTextEvent(utf8Bytes: ByteArray?) {}

        override fun sendTouchEvent(action: Int, pointerId: Int, x: Int, y: Int) {}

        override fun sendStylusEvent(
            x: Float,
            y: Float,
            pressure: Int,
            tiltX: Int,
            tiltY: Int,
            orientation: Int,
            buttons: Int,
            eraser: Boolean,
            mouseMode: Boolean,
        ) {}
    }

    @Test
    fun `one-finger relative cursor move injects relative mouse motion`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)

        sender.sendCursorMove(12.5f, -7.25f, true)

        assertEquals(
            listOf(MouseEventRecord(12.5f, -7.25f, InputStub.BUTTON_UNDEFINED, false, true)),
            stub.mouseEvents,
        )
    }

    @Test
    fun `trackpad tap injects relative down then up click for left and right buttons`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub).apply { trackpadTapToClick = true }
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)

        strategy.onTap(InputStub.BUTTON_LEFT)
        strategy.onTap(InputStub.BUTTON_RIGHT)

        assertEquals(
            listOf(
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_RIGHT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_RIGHT, false, true),
            ),
            stub.mouseEvents,
        )
    }

    @Test
    fun `trackpad two-finger scroll forwards wheel deltas`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)

        strategy.onScroll(-14.5f, 32.0f)

        assertEquals(listOf(WheelEventRecord(-14.5f, 32.0f)), stub.wheelEvents)
    }

    @Test
    fun `trackpad onPressAndHold followed by cancel releases held button once`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub).apply { trackpadTapToClick = true }
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)

        assertTrue(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
        strategy.cancel()
        // Calling cancel() again must be a no-op so no duplicate mouse-up is injected.
        strategy.cancel()

        assertEquals(
            listOf(
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
            ),
            stub.mouseEvents,
        )
    }

    @Test
    fun `trackpad cancel with no held button emits nothing`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)

        strategy.cancel()

        assertTrue(stub.mouseEvents.isEmpty())
    }

    @Test
    fun `trackpad ACTION_CANCEL motion event also releases held button`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub).apply { trackpadTapToClick = true }
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)
        val cancelEvent = mockk<MotionEvent> {
            every { actionMasked } returns MotionEvent.ACTION_CANCEL
        }

        assertTrue(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
        strategy.onMotionEvent(cancelEvent)

        assertEquals(
            listOf(
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
            ),
            stub.mouseEvents,
        )
    }

    @Test
    fun `tapToMove blocks non-forced press-and-hold while allowing forced drag`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub).apply {
            trackpadTapToClick = true
            tapToMove = true
        }
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender)

        assertFalse(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
        assertTrue(stub.mouseEvents.isEmpty())

        assertTrue(strategy.onPressAndHold(InputStub.BUTTON_LEFT, true))
        strategy.cancel()

        assertEquals(
            listOf(
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
            ),
            stub.mouseEvents,
        )
    }

    @Test
    fun `default trackpadTapToClick false suppresses touchscreen taps and holds while preserving scroll and cursor move`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)
        assertFalse(sender.trackpadTapToClick)
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender, false)

        strategy.onTap(InputStub.BUTTON_LEFT)
        strategy.onTap(InputStub.BUTTON_RIGHT)
        assertFalse(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
        assertFalse(strategy.onPressAndHold(InputStub.BUTTON_LEFT, true))
        assertTrue(stub.mouseEvents.isEmpty())

        strategy.onScroll(4.0f, -8.5f)
        sender.sendCursorMove(9.0f, -3.5f, true)

        assertEquals(listOf(WheelEventRecord(4.0f, -8.5f)), stub.wheelEvents)
        assertEquals(
            listOf(MouseEventRecord(9.0f, -3.5f, InputStub.BUTTON_UNDEFINED, false, true)),
            stub.mouseEvents,
        )
    }

    @Test
    fun `hardware touchpad strategy still allows taps and press-and-hold when trackpadTapToClick is false`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)
        assertFalse(sender.trackpadTapToClick)
        val strategy = InputStrategyInterface.TrackpadInputStrategy(sender, true)

        strategy.onTap(InputStub.BUTTON_LEFT)
        assertTrue(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
        strategy.cancel()

        assertEquals(
            listOf(
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, true),
                MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, true),
            ),
            stub.mouseEvents,
        )
    }

    @Test
    fun `simulated touch strategy onPressAndHold and cancel releases held absolute button cleanly`() {
        val stub = RecordingInputStub()
        val sender = InputEventSender(stub)
        mockkStatic(ViewConfiguration::class)
        try {
            val viewConfig = mockk<ViewConfiguration> {
                every { scaledDoubleTapSlop } returns 100
            }
            every { ViewConfiguration.getDoubleTapTimeout() } returns 300
            every { ViewConfiguration.get(any()) } returns viewConfig

            val strategy = InputStrategyInterface.SimulatedTouchInputStrategy(
                mockk<RenderData>(relaxed = true),
                sender,
                mockk<Context>(),
            )

            assertTrue(strategy.onPressAndHold(InputStub.BUTTON_LEFT, false))
            strategy.cancel()
            strategy.cancel()
            strategy.onScroll(5.0f, -10.0f)

            assertEquals(
                listOf(
                    MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, true, false),
                    MouseEventRecord(0f, 0f, InputStub.BUTTON_LEFT, false, false),
                ),
                stub.mouseEvents,
            )
            assertEquals(listOf(WheelEventRecord(5.0f, -10.0f)), stub.wheelEvents)
        } finally {
            unmockkStatic(ViewConfiguration::class)
        }
    }
}
