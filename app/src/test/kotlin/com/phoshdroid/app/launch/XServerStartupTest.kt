package com.phoshdroid.app.launch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class XServerStartupTest {
    @Test
    fun `fresh start with pre-init thread error retries in-process`() {
        assertEquals(
            XServerOutcome.RetryInProcess("x11_start_failed"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = false,
                threadError = "UnsatisfiedLinkError",
                socketExists = false,
            ),
        )
    }

    @Test
    fun `post-init thread error requires process restart`() {
        assertEquals(
            XServerOutcome.RestartProcess("x11_start_failed"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = true,
                threadError = "Looper crashed",
                socketExists = true,
            ),
        )
    }

    @Test
    fun `already started server with thread error requires process restart`() {
        assertEquals(
            XServerOutcome.RestartProcess("x11_start_failed"),
            XServerStartup.decide(
                alreadyStarted = true,
                threadStarted = true,
                threadError = "boom",
                socketExists = false,
            ),
        )
    }

    @Test
    fun `fresh start with thread started and socket present is ready`() {
        assertEquals(
            XServerOutcome.Ready,
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = true,
                threadError = null,
                socketExists = true,
            ),
        )
    }

    @Test
    fun `already started server with socket present is ready`() {
        assertEquals(
            XServerOutcome.Ready,
            XServerStartup.decide(
                alreadyStarted = true,
                threadStarted = true,
                threadError = null,
                socketExists = true,
            ),
        )
    }

    @Test
    fun `fresh start whose thread exited without initializing retries in-process`() {
        assertEquals(
            XServerOutcome.RetryInProcess("x11_start_timeout"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = false,
                threadError = null,
                socketExists = false,
                threadStillRunning = false,
            ),
        )
        // Even if a stale socket appeared, an unstarted thread cannot claim readiness.
        assertEquals(
            XServerOutcome.RetryInProcess("x11_start_timeout"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = false,
                threadError = null,
                socketExists = true,
                threadStillRunning = false,
            ),
        )
    }

    @Test
    fun `fresh start whose init thread is still hung requires process restart`() {
        assertEquals(
            XServerOutcome.RestartProcess("x11_start_timeout"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = false,
                threadError = null,
                socketExists = false,
                threadStillRunning = true,
            ),
        )
        assertEquals(
            XServerOutcome.RestartProcess("x11_start_timeout"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = false,
                threadError = null,
                socketExists = true,
                threadStillRunning = true,
            ),
        )
    }

    @Test
    fun `started server with missing socket requires process restart`() {
        assertEquals(
            XServerOutcome.RestartProcess("x11_socket_missing"),
            XServerStartup.decide(
                alreadyStarted = false,
                threadStarted = true,
                threadError = null,
                socketExists = false,
            ),
        )
        assertEquals(
            XServerOutcome.RestartProcess("x11_socket_missing"),
            XServerStartup.decide(
                alreadyStarted = true,
                threadStarted = true,
                threadError = null,
                socketExists = false,
            ),
        )
    }
}
