package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionLifecycleTest {
    @Test
    fun `requestStart followed by onStartFailed returns to IDLE`() {
        val lifecycle = SessionLifecycle()
        val gen = lifecycle.requestStart()
        assertTrue(gen > 0L)
        assertTrue(lifecycle.isRunning())
        assertTrue(lifecycle.isActiveOrStopping())
        assertFalse(lifecycle.isStopping())

        lifecycle.onStartFailed(gen)
        assertFalse(lifecycle.isRunning())
        assertFalse(lifecycle.isStopping())
        assertFalse(lifecycle.isActiveOrStopping())
        assertEquals(-1L, lifecycle.claimStart(gen))
    }

    @Test
    fun `beginStop drops isRunning while isStopping stays true until onStopCompleted`() {
        val lifecycle = SessionLifecycle()
        val gen = lifecycle.requestStart()
        assertEquals(gen, lifecycle.claimStart(gen))
        assertTrue(lifecycle.onProcessStarted(gen))

        assertTrue(lifecycle.beginStop(gen))
        assertFalse(lifecycle.isRunning())
        assertTrue(lifecycle.isStopping())
        assertTrue(lifecycle.isActiveOrStopping())
        assertNull(lifecycle.beginStopAny())

        lifecycle.onStopCompleted(gen)
        assertFalse(lifecycle.isRunning())
        assertFalse(lifecycle.isStopping())
        assertFalse(lifecycle.isActiveOrStopping())
    }

    @Test
    fun `stale generation beginStop, onStopCompleted and onExited cannot touch a newer generation`() {
        val lifecycle = SessionLifecycle()
        val oldGen = lifecycle.requestStart()
        assertEquals(oldGen, lifecycle.claimStart(oldGen))
        assertTrue(lifecycle.onProcessStarted(oldGen))

        val newGen = lifecycle.requestStart()
        assertTrue(newGen > oldGen)
        assertEquals(newGen, lifecycle.claimStart(newGen))
        assertTrue(lifecycle.onProcessStarted(newGen))

        assertFalse(lifecycle.beginStop(oldGen))
        assertTrue(lifecycle.isRunning())
        assertTrue(lifecycle.isCurrent(newGen))
        assertFalse(lifecycle.isCurrent(oldGen))

        assertFalse(lifecycle.onExited(oldGen, exitCode = 137, atMs = 1_000L))
        assertTrue(lifecycle.isRunning())
        assertEquals(Int.MIN_VALUE, lifecycle.lastExitCode)
        assertEquals(0L, lifecycle.lastExitAtMs)

        assertTrue(lifecycle.beginStop(newGen))
        lifecycle.onStopCompleted(oldGen)
        assertTrue(lifecycle.isStopping())
        lifecycle.onStopCompleted(newGen)
        assertFalse(lifecycle.isStopping())
    }

    @Test
    fun `claimStart rejects stale generation after beginStopAny or a newer requestStart`() {
        val lifecycle = SessionLifecycle()
        val gen1 = lifecycle.requestStart()
        assertEquals(gen1, lifecycle.beginStopAny())
        assertEquals(-1L, lifecycle.claimStart(gen1))

        lifecycle.onStopCompleted(gen1)
        assertEquals(-1L, lifecycle.claimStart(gen1))

        val gen2 = lifecycle.requestStart()
        val gen3 = lifecycle.requestStart()
        assertEquals(-1L, lifecycle.claimStart(gen2))
        assertEquals(gen3, lifecycle.claimStart(gen3))
    }

    @Test
    fun `beginRetry keeps isRunning true and concurrent beginStopAny rejects onProcessStarted`() {
        val lifecycle = SessionLifecycle()
        val gen = lifecycle.requestStart()
        assertEquals(gen, lifecycle.claimStart(gen))
        assertTrue(lifecycle.onProcessStarted(gen))

        assertTrue(lifecycle.beginRetry(gen))
        assertTrue(lifecycle.isRunning())
        assertTrue(lifecycle.isCurrent(gen))

        assertEquals(gen, lifecycle.beginStopAny())
        assertFalse(lifecycle.isRunning())
        assertTrue(lifecycle.isStopping())
        assertFalse(lifecycle.onProcessStarted(gen))
    }

    @Test
    fun `onExited records exit code and timestamp atomically and is ignored once STOPPING`() {
        val lifecycle = SessionLifecycle()
        val gen1 = lifecycle.requestStart()
        assertEquals(gen1, lifecycle.claimStart(gen1))
        assertTrue(lifecycle.onProcessStarted(gen1))

        assertTrue(lifecycle.onExited(gen1, exitCode = 42, atMs = 99_000L))
        assertFalse(lifecycle.isRunning())
        assertFalse(lifecycle.isActiveOrStopping())
        assertEquals(42, lifecycle.lastExitCode)
        assertEquals(99_000L, lifecycle.lastExitAtMs)

        val gen2 = lifecycle.requestStart()
        assertEquals(gen2, lifecycle.claimStart(gen2))
        assertTrue(lifecycle.onProcessStarted(gen2))
        assertTrue(lifecycle.beginStop(gen2))

        assertFalse(lifecycle.onExited(gen2, exitCode = 1, atMs = 123_000L))
        assertTrue(lifecycle.isStopping())
        assertEquals(42, lifecycle.lastExitCode)
        assertEquals(99_000L, lifecycle.lastExitAtMs)
    }
}
