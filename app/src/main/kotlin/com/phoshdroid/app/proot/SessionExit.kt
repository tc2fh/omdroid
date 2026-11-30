package com.phoshdroid.app.proot

import com.phoshdroid.app.launch.SessionAction

/** What the monitor thread should do after a guest process exits. */
enum class ExitDisposition {
    IGNORE_STOPPING,
    FINISH_REQUESTED,
    RETRY,
    FINISH_SESSION,
}

/**
 * What to do with the exit of a guest that ended on its own.
 *
 * Round 2 retried any non-zero exit and then left `active` set when the retry
 * succeeded, so a dead session still looked alive. The retry exists for one
 * case only: a guest that collapses during cold start (a stale prefix, Android
 * settling) usually comes up on the second attempt. A session that ran for an
 * hour and then exited — the user logged out of Hyprland, or the guest
 * crashed on real work — must not be silently restarted on state that is now
 * stale.
 */
object SessionExit {
    /** A session that dies inside this window is a cold-start collapse worth one retry. */
    const val RETRY_WINDOW_MS = 30_000L

    fun shouldRetry(
        exitCode: Int,
        ranForMs: Long,
    ): Boolean = exitCode != 0 && ranForMs < RETRY_WINDOW_MS

    fun decide(
        exitCode: Int,
        ranForMs: Long,
        stopping: Boolean,
        userRequest: SessionAction?,
        alreadyRetried: Boolean,
        canRetry: Boolean = true,
    ): ExitDisposition =
        when {
            stopping -> ExitDisposition.IGNORE_STOPPING
            userRequest != null -> ExitDisposition.FINISH_REQUESTED
            !alreadyRetried && canRetry && shouldRetry(exitCode, ranForMs) -> ExitDisposition.RETRY
            else -> ExitDisposition.FINISH_SESSION
        }
}
