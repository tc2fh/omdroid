package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.SessionAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionExitTest {

    @Test
    fun `retries a non-zero exit inside the cold-start window`() {
        assertTrue(SessionExit.shouldRetry(exitCode = 1, ranForMs = 5_000))
    }

    @Test
    fun `does not retry an exit 0`() {
        assertFalse(SessionExit.shouldRetry(exitCode = 0, ranForMs = 5_000))
    }

    @Test
    fun `does not retry once the session outlived the window`() {
        assertFalse(SessionExit.shouldRetry(exitCode = 1, ranForMs = SessionExit.RETRY_WINDOW_MS))
        assertFalse(SessionExit.shouldRetry(exitCode = 1, ranForMs = 3_600_000))
    }

    @Test
    fun `does not retry an exit 0 that outlived the window`() {
        assertFalse(SessionExit.shouldRetry(exitCode = 0, ranForMs = 3_600_000))
    }

    @Test
    fun `stopping takes highest priority over userRequest and retry`() {
        assertEquals(
            ExitDisposition.IGNORE_STOPPING,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = 1_000,
                stopping = true,
                userRequest = SessionAction.RESTART,
                alreadyRetried = false,
                canRetry = true,
            ),
        )
    }

    @Test
    fun `userRequest wins over retry on both initial attempt and post-retry exit`() {
        assertEquals(
            ExitDisposition.FINISH_REQUESTED,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = 1_000,
                stopping = false,
                userRequest = SessionAction.STOP,
                alreadyRetried = false,
                canRetry = true,
            ),
        )
        assertEquals(
            ExitDisposition.FINISH_REQUESTED,
            SessionExit.decide(
                exitCode = 0,
                ranForMs = 120_000,
                stopping = false,
                userRequest = SessionAction.SHUTDOWN,
                alreadyRetried = true,
                canRetry = true,
            ),
        )
    }

    @Test
    fun `decide retries once when eligible and finishes session otherwise`() {
        assertEquals(
            ExitDisposition.RETRY,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = 5_000,
                stopping = false,
                userRequest = null,
                alreadyRetried = false,
                canRetry = true,
            ),
        )
        assertEquals(
            ExitDisposition.FINISH_SESSION,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = 5_000,
                stopping = false,
                userRequest = null,
                alreadyRetried = true,
                canRetry = true,
            ),
        )
        assertEquals(
            ExitDisposition.FINISH_SESSION,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = 5_000,
                stopping = false,
                userRequest = null,
                alreadyRetried = false,
                canRetry = false,
            ),
        )
        assertEquals(
            ExitDisposition.FINISH_SESSION,
            SessionExit.decide(
                exitCode = 0,
                ranForMs = 5_000,
                stopping = false,
                userRequest = null,
                alreadyRetried = false,
                canRetry = true,
            ),
        )
        assertEquals(
            ExitDisposition.FINISH_SESSION,
            SessionExit.decide(
                exitCode = 1,
                ranForMs = SessionExit.RETRY_WINDOW_MS,
                stopping = false,
                userRequest = null,
                alreadyRetried = false,
                canRetry = true,
            ),
        )
    }
}
