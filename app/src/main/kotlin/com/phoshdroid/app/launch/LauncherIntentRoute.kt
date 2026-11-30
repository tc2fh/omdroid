package com.phoshdroid.app.launch

/** What `LauncherActivity` does with an incoming intent in `onCreate` or `onNewIntent`. */
sealed interface LauncherRoute {
    /** Forward a legacy `ACTION_SETTINGS` intent to `SettingsActivity`. */
    data object OpenSettings : LauncherRoute

    /** A display-shift restart is already tearing this process down: do nothing. */
    data object Ignore : LauncherRoute

    /** The guest or factory reset asked for a fresh session start. */
    data object Restart : LauncherRoute

    /** The session ended on its own; show the ended screen with [exitCode]. */
    data class ShowEnded(
        val exitCode: Int,
    ) : LauncherRoute

    /** Standard launch path, delegated to [LaunchDecision]. */
    data class Launch(
        val action: LaunchAction,
    ) : LauncherRoute
}

/**
 * Pure intent-routing rule shared by `LauncherActivity.onCreate` and `onNewIntent`.
 *
 * Priority order:
 * 1. [ACTION_SETTINGS] always opens Settings, even while a session or bootstrap is running.
 * 2. `restartInFlight` suppresses every non-settings launch while the process restarts.
 * 3. `sessionRestart` starts a fresh session (guest reboot or factory reset).
 * 4. `sessionEndedExitCode` shows the session-ended screen without auto-starting.
 * 5. Otherwise delegates to [LaunchDecision.decide].
 */
object LauncherIntentRoute {
    const val ACTION_SETTINGS = "com.phoshdroid.app.SETTINGS"

    fun decide(
        action: String?,
        restartInFlight: Boolean,
        sessionRestart: Boolean,
        sessionEndedExitCode: Int?,
        bootstrapInProgress: Boolean,
        bootstrapCompleted: Boolean,
        sessionRunning: Boolean,
    ): LauncherRoute =
        when {
            action == ACTION_SETTINGS -> LauncherRoute.OpenSettings
            restartInFlight -> LauncherRoute.Ignore
            sessionRestart -> LauncherRoute.Restart
            sessionEndedExitCode != null -> LauncherRoute.ShowEnded(sessionEndedExitCode)
            else ->
                LauncherRoute.Launch(
                    LaunchDecision.decide(
                        bootstrapInProgress = bootstrapInProgress,
                        bootstrapCompleted = bootstrapCompleted,
                        sessionRunning = sessionRunning,
                    ),
                )
        }
}
