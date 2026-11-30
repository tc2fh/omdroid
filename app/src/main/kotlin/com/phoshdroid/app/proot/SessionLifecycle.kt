package com.phoshdroid.app.proot

/**
 * Pure, thread-safe session lifecycle state machine shared across [ProotService] threads and
 * launchers.
 *
 * Each start request receives a monotonically increasing [generation]. Stale callbacks (an old
 * service's `onDestroy`, an old monitor thread's exit, a superseded start intent) carry their
 * generation and cannot clobber a newer session.
 */
class SessionLifecycle {
    enum class State {
        IDLE,
        STARTING,
        RUNNING,
        RETRYING,
        STOPPING,
    }

    private val lock = Any()
    private var state: State = State.IDLE
    private var generation: Long = 0L
    private var _lastExitCode: Int = Int.MIN_VALUE
    private var _lastExitAtMs: Long = 0L

    /** Exit code of the last guest that ended on its own; [Int.MIN_VALUE] if none yet. */
    val lastExitCode: Int
        get() = synchronized(lock) { _lastExitCode }

    /** Wall-clock time of that exit, `0` if none yet. */
    val lastExitAtMs: Long
        get() = synchronized(lock) { _lastExitAtMs }

    /** Reserves a new generation before sending the foreground-service start intent. */
    fun requestStart(): Long =
        synchronized(lock) {
            generation += 1L
            state = State.STARTING
            generation
        }

    /** Rolls back [requestStart] if `startForegroundService` threw before reaching the service. */
    fun onStartFailed(gen: Long) =
        synchronized(lock) {
            if (generation == gen && state == State.STARTING) {
                state = State.IDLE
            }
        }

    /**
     * Claims ownership of a start intent in `onStartCommand`.
     *
     * When [requestedGen] > 0, succeeds only if it still matches the current [State.STARTING]
     * generation (returning `-1L` if superseded by a stop or a newer start). When [requestedGen]
     * <= 0 (a legacy caller with no generation extra), allocates a fresh generation.
     */
    fun claimStart(requestedGen: Long): Long =
        synchronized(lock) {
            if (requestedGen > 0L) {
                if (requestedGen == generation && state == State.STARTING) {
                    requestedGen
                } else {
                    -1L
                }
            } else {
                generation += 1L
                state = State.STARTING
                generation
            }
        }

    /** Marks the guest process as live for [gen]; returns false if [gen] was superseded or stopped. */
    fun onProcessStarted(gen: Long): Boolean =
        synchronized(lock) {
            if (generation == gen && (state == State.STARTING || state == State.RETRYING)) {
                state = State.RUNNING
                true
            } else {
                false
            }
        }

    /** Moves [gen] from [State.RUNNING] to [State.RETRYING] so [isRunning] stays true during retry. */
    fun beginRetry(gen: Long): Boolean =
        synchronized(lock) {
            if (generation == gen && state == State.RUNNING) {
                state = State.RETRYING
                true
            } else {
                false
            }
        }

    /**
     * Transitions [gen] into [State.STOPPING] if it is still active. Used by `onDestroy`, so a
     * stale service instance can never stop a newer generation.
     */
    fun beginStop(gen: Long): Boolean =
        synchronized(lock) {
            if (generation == gen && isActiveState(state)) {
                state = State.STOPPING
                true
            } else {
                false
            }
        }

    /**
     * Transitions whichever active generation is running into [State.STOPPING] and returns its
     * generation, or `null` if already [State.IDLE] or [State.STOPPING].
     */
    fun beginStopAny(): Long? =
        synchronized(lock) {
            if (isActiveState(state)) {
                state = State.STOPPING
                generation
            } else {
                null
            }
        }

    /** Completes [State.STOPPING] -> [State.IDLE] for [gen] once async process teardown finishes. */
    fun onStopCompleted(gen: Long) =
        synchronized(lock) {
            if (generation == gen && state == State.STOPPING) {
                state = State.IDLE
            }
        }

    /**
     * Records a guest exit atomically before dropping out of the active state. Ignored if [gen]
     * is stale or already [State.IDLE]/[State.STOPPING].
     */
    fun onExited(
        gen: Long,
        exitCode: Int,
        atMs: Long,
    ): Boolean =
        synchronized(lock) {
            if (generation == gen && isActiveState(state)) {
                _lastExitCode = exitCode
                _lastExitAtMs = atMs
                state = State.IDLE
                true
            } else {
                false
            }
        }

    fun isRunning(): Boolean = synchronized(lock) { isActiveState(state) }

    fun isStopping(): Boolean = synchronized(lock) { state == State.STOPPING }

    fun isActiveOrStopping(): Boolean = synchronized(lock) { state != State.IDLE }

    fun isCurrent(gen: Long): Boolean =
        synchronized(lock) {
            generation == gen && isActiveState(state)
        }

    private fun isActiveState(current: State): Boolean =
        current == State.STARTING || current == State.RUNNING || current == State.RETRYING
}
