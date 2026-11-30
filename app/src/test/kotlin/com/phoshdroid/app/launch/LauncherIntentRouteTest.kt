package com.phoshdroid.app.launch

import com.phoshdroid.app.LauncherActivity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LauncherIntentRouteTest {
    @Test
    fun `action settings constant stays aligned with LauncherActivity`() {
        assertEquals("com.phoshdroid.app.SETTINGS", LauncherIntentRoute.ACTION_SETTINGS)
        assertEquals(LauncherIntentRoute.ACTION_SETTINGS, LauncherActivity.ACTION_SETTINGS)
    }

    @Test
    fun `opens settings while session is running and bootstrap completed`() {
        assertEquals(
            LauncherRoute.OpenSettings,
            LauncherIntentRoute.decide(
                action = LauncherIntentRoute.ACTION_SETTINGS,
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = null,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `opens settings while bootstrap is in progress`() {
        assertEquals(
            LauncherRoute.OpenSettings,
            LauncherIntentRoute.decide(
                action = LauncherIntentRoute.ACTION_SETTINGS,
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = null,
                bootstrapInProgress = true,
                bootstrapCompleted = false,
                sessionRunning = false,
            ),
        )
    }

    @Test
    fun `action settings has highest priority over restartInFlight, sessionRestart, and sessionEnded`() {
        assertEquals(
            LauncherRoute.OpenSettings,
            LauncherIntentRoute.decide(
                action = LauncherIntentRoute.ACTION_SETTINGS,
                restartInFlight = true,
                sessionRestart = true,
                sessionEndedExitCode = 1,
                bootstrapInProgress = true,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `restartInFlight ignores sessionRestart, sessionEnded, and normal launch`() {
        assertEquals(
            LauncherRoute.Ignore,
            LauncherIntentRoute.decide(
                action = "android.intent.action.MAIN",
                restartInFlight = true,
                sessionRestart = true,
                sessionEndedExitCode = 0,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `sessionRestart wins during a running session`() {
        assertEquals(
            LauncherRoute.Restart,
            LauncherIntentRoute.decide(
                action = null,
                restartInFlight = false,
                sessionRestart = true,
                sessionEndedExitCode = null,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `sessionRestart wins over sessionEndedExitCode`() {
        assertEquals(
            LauncherRoute.Restart,
            LauncherIntentRoute.decide(
                action = null,
                restartInFlight = false,
                sessionRestart = true,
                sessionEndedExitCode = 137,
                bootstrapInProgress = false,
                bootstrapCompleted = false,
                sessionRunning = false,
            ),
        )
    }

    @Test
    fun `sessionEndedExitCode shows ended screen with clean exit code over LaunchDecision`() {
        assertEquals(
            LauncherRoute.ShowEnded(0),
            LauncherIntentRoute.decide(
                action = null,
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = 0,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `sessionEndedExitCode preserves non-zero exit code`() {
        assertEquals(
            LauncherRoute.ShowEnded(139),
            LauncherIntentRoute.decide(
                action = "android.intent.action.MAIN",
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = 139,
                bootstrapInProgress = true,
                bootstrapCompleted = false,
                sessionRunning = false,
            ),
        )
    }

    @Test
    fun `delegates to LaunchDecision WAIT when bootstrap is in progress`() {
        assertEquals(
            LauncherRoute.Launch(LaunchAction.WAIT),
            LauncherIntentRoute.decide(
                action = "android.intent.action.MAIN",
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = null,
                bootstrapInProgress = true,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `delegates to LaunchDecision FORWARD when bootstrap completed and session running`() {
        assertEquals(
            LauncherRoute.Launch(LaunchAction.FORWARD),
            LauncherIntentRoute.decide(
                action = "android.intent.action.MAIN",
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = null,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = true,
            ),
        )
    }

    @Test
    fun `delegates to LaunchDecision START when no session is running`() {
        assertEquals(
            LauncherRoute.Launch(LaunchAction.START),
            LauncherIntentRoute.decide(
                action = null,
                restartInFlight = false,
                sessionRestart = false,
                sessionEndedExitCode = null,
                bootstrapInProgress = false,
                bootstrapCompleted = true,
                sessionRunning = false,
            ),
        )
    }
}
