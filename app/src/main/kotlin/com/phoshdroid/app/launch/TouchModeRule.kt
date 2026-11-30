package com.phoshdroid.app.launch

/**
 * Pure rules for the user's default touch input mode and trackpad settings.
 *
 * Termux:X11 stores `touchMode` as `"1"` (simulated trackpad) or `"3"` (direct multi-touch),
 * `trackpadSpeedFactor` as an integer percentage (`25`..`300`, default `100`),
 * `trackpadTapToClick` as a boolean (default `false`), and `tapToMove` as a boolean.
 */
object TouchModeRule {
    const val MODE_TRACKPAD = "1"
    const val MODE_DIRECT_TOUCH = "3"

    const val DEFAULT_SPEED_PERCENT = 100
    const val MIN_SPEED_PERCENT = 25
    const val MAX_SPEED_PERCENT = 300

    fun resolveTouchMode(raw: String?): String =
        when (raw?.trim()?.lowercase()) {
            MODE_TRACKPAD, "trackpad" -> MODE_TRACKPAD
            else -> MODE_DIRECT_TOUCH
        }

    fun isTrackpadMode(raw: String?): Boolean =
        resolveTouchMode(raw) == MODE_TRACKPAD

    fun resolveSpeedPercent(raw: String?): Int =
        raw?.trim()?.toIntOrNull()?.coerceIn(MIN_SPEED_PERCENT, MAX_SPEED_PERCENT)
            ?: DEFAULT_SPEED_PERCENT

    fun resolveTapToClick(raw: Boolean = false): Boolean = raw

    fun resolveTapToMove(raw: Boolean): Boolean = raw

    fun effectiveTapToMove(tapToClick: Boolean, tapToMove: Boolean): Boolean = tapToClick && tapToMove
}
