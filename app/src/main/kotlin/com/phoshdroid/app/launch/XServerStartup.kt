package com.phoshdroid.app.launch

/** Outcome of starting or checking the in-process X11 server before launching the guest. */
sealed interface XServerOutcome {
    data object Ready : XServerOutcome

    data class RetryInProcess(val reason: String) : XServerOutcome

    data class RestartProcess(val reason: String) : XServerOutcome
}

/**
 * Pure decision for in-process X11 server startup.
 *
 * A server that failed or exited cleanly before ever coming up can be retried in-process. Once the
 * server thread has already initialized, is still hung inside native init, or was started earlier,
 * a second X server on `:0` cannot be started safely into shared native globals, so the user must
 * restart the app process.
 */
object XServerStartup {
    fun decide(
        alreadyStarted: Boolean,
        threadStarted: Boolean,
        threadError: String?,
        socketExists: Boolean,
        threadStillRunning: Boolean = false,
    ): XServerOutcome =
        when {
            threadError != null ->
                if (alreadyStarted || threadStarted) {
                    XServerOutcome.RestartProcess("x11_start_failed")
                } else {
                    XServerOutcome.RetryInProcess("x11_start_failed")
                }
            socketExists && (alreadyStarted || threadStarted) -> XServerOutcome.Ready
            !alreadyStarted && !threadStarted ->
                if (threadStillRunning) {
                    XServerOutcome.RestartProcess("x11_start_timeout")
                } else {
                    XServerOutcome.RetryInProcess("x11_start_timeout")
                }
            else -> XServerOutcome.RestartProcess("x11_socket_missing")
        }
}
