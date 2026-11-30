package com.phoshdroid.app.settings

import android.content.Context
import android.content.SharedPreferences
import com.phoshdroid.app.launch.TouchModeRule

class PhoshdroidPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var scaleFactor: Float
        get() = prefs.getFloat("scale_factor", 1.0f)
        set(value) = prefs.edit().putFloat("scale_factor", value).apply()

    var orientation: Orientation
        get() = Orientation.entries.find { it.value == prefs.getString("orientation", "auto") }
            ?: Orientation.AUTO
        set(value) = prefs.edit().putString("orientation", value.value).apply()

    var dpiOverride: Int?
        get() = prefs.getInt("dpi_override", -1).takeIf { it > 0 }
        set(value) = prefs.edit().putInt("dpi_override", value ?: -1).apply()

    var desktopEnvironment: DesktopEnvironment
        get() = DesktopEnvironment.entries.find {
            it.value == prefs.getString("de", "omarchy")
        } ?: DesktopEnvironment.OMARCHY
        set(value) = prefs.edit().putString("de", value.value).apply()

    /**
     * Omarchy's UI scale: `auto` (resolved from the density by
     * [com.phoshdroid.app.launch.UiScale.resolve]), `1` or `2`. Hyprland needs
     * an integer scale, so a stored choice keeps meaning itself.
     */
    var uiScale: String
        get() = prefs.getString("ui_scale", com.phoshdroid.app.launch.UiScale.AUTO)
            ?: com.phoshdroid.app.launch.UiScale.AUTO
        set(value) = prefs.edit().putString("ui_scale", value).apply()

    /**
     * Which GPU path the guest uses: `auto` (KGSL when the Adreno node is usable, software
     * otherwise), `kgsl` or `software`. Resolved at session start by
     * [com.phoshdroid.app.launch.GpuModeRule.resolve].
     */
    var gpuMode: String
        get() = com.phoshdroid.app.launch.GpuModeRule.normalise(prefs.getString("gpu_mode", null))
        set(value) = prefs.edit().putString("gpu_mode", value).apply()

    /**
     * Whether the app may write Android's `settings_enable_monitor_phantom_procs=false` at session
     * start (only possible with the `WRITE_SECURE_SETTINGS` grant). On by default; the switch is the
     * way back for a user who wants Android's own limit left alone.
     */
    var phantomLimitFix: Boolean
        get() = prefs.getBoolean("phantom_limit_fix", true)
        set(value) = prefs.edit().putBoolean("phantom_limit_fix", value).apply()

    /** Panel refresh reported to the guest, in millihertz (Hyprland's unit). */
    var refreshMhz: Int
        get() = prefs.getString("refresh_mhz", "120000")?.toIntOrNull() ?: 120_000
        set(value) = prefs.edit().putString("refresh_mhz", value.toString()).apply()

    /**
     * Whether the Android keyboard follows the desktop's text focus: shown when a guest client
     * focuses a text field and hidden when it loses focus. The rule that also weighs a hardware
     * keyboard in use and the dock state is [com.phoshdroid.app.ime.ImeFocusRule].
     *
     * On by default: the guest's sensor now really sees a client's text focus — the browser with
     * `--enable-wayland-ime` and the shell's own search field both opt in — so the mechanism has
     * something to follow. It only fires in clients that use `zwp_text_input_v3`, so a terminal
     * (which has no text-input protocol at all) simply never asks for the keyboard; the
     * extra-keys bar's button is still there for those.
     */
    var keyboardFollowsFocus: Boolean
        get() = prefs.getBoolean(KEY_KEYBOARD_FOLLOWS_FOCUS, true)
        set(value) = prefs.edit().putBoolean(KEY_KEYBOARD_FOLLOWS_FOCUS, value).apply()

    /**
     * Default touch input mode seeded into Termux:X11 at session start: `"3"` (direct touch,
     * default) or `"1"` (trackpad mode). Normalised by [TouchModeRule.resolveTouchMode].
     */
    var defaultTouchMode: String
        get() = TouchModeRule.resolveTouchMode(prefs.getString(KEY_DEFAULT_TOUCH_MODE, TouchModeRule.MODE_DIRECT_TOUCH))
        set(value) = prefs.edit().putString(KEY_DEFAULT_TOUCH_MODE, TouchModeRule.resolveTouchMode(value)).apply()

    /**
     * Trackpad cursor speed multiplier as a percentage (`25`..`300`, default `100`).
     * Stored as a String in SharedPreferences because the settings screen binds this key to a
     * [androidx.preference.ListPreference].
     */
    var trackpadSpeedPercent: Int
        get() = TouchModeRule.resolveSpeedPercent(prefs.getString(KEY_TRACKPAD_SPEED, null))
        set(value) =
            prefs
                .edit()
                .putString(KEY_TRACKPAD_SPEED, TouchModeRule.resolveSpeedPercent(value.toString()).toString())
                .apply()

    /**
     * Whether tapping the trackpad surface fires clicks (`true`) instead of using the dedicated
     * on-screen Left and Right click buttons (`false`, default).
     */
    var trackpadTapToClick: Boolean
        get() = TouchModeRule.resolveTapToClick(prefs.getBoolean(KEY_TRACKPAD_TAP_TO_CLICK, false))
        set(value) = prefs.edit().putBoolean(KEY_TRACKPAD_TAP_TO_CLICK, TouchModeRule.resolveTapToClick(value)).apply()

    /**
     * Whether dragging in trackpad mode uses double-tap-and-drag (`true`) instead of long-press
     * (`false`, default).
     */
    var trackpadTapToMove: Boolean
        get() = TouchModeRule.resolveTapToMove(prefs.getBoolean(KEY_TRACKPAD_TAP_TO_MOVE, false))
        set(value) = prefs.edit().putBoolean(KEY_TRACKPAD_TAP_TO_MOVE, TouchModeRule.resolveTapToMove(value)).apply()

    /**
     * How Android storage reaches the guest (`~/Phone`, contract section 10): `on` (default),
     * `auto` (share only while the app holds all-files access) or `off`. The decision itself is
     * [com.phoshdroid.app.storage.ShareRule.resolve], called from the session start.
     */
    var bindSdcardMode: String
        get() =
            com.phoshdroid.app.storage.ShareRule.modeFor(
                prefs.getString(com.phoshdroid.app.storage.ShareRule.KEY, null),
                if (prefs.contains(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY)) {
                    prefs.getBoolean(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY, false)
                } else {
                    null
                },
            )
        set(value) =
            prefs
                .edit()
                .putString(com.phoshdroid.app.storage.ShareRule.KEY, com.phoshdroid.app.storage.ShareRule.normalise(value))
                .remove(com.phoshdroid.app.storage.ShareRule.LEGACY_KEY)
                .apply()

    var customStartupScript: String?
        get() = prefs.getString("custom_startup", null)
        set(value) = prefs.edit().putString("custom_startup", value).apply()

    var showTerminal: Boolean
        get() = prefs.getBoolean("show_terminal", false)
        set(value) = prefs.edit().putBoolean("show_terminal", value).apply()

    fun toProotConfig(): ProotConfig {
        return ProotConfig(
            scaleFactor = scaleFactor,
            orientation = orientation,
            dpiOverride = dpiOverride,
            desktopEnvironment = desktopEnvironment,
            customStartupScript = customStartupScript,
        )
    }

    companion object {
        const val PREFS_NAME = "phoshdroid_prefs"
        const val KEY_KEYBOARD_FOLLOWS_FOCUS = "keyboard_follows_focus"
        const val KEY_DEFAULT_TOUCH_MODE = "default_touch_mode"
        const val KEY_TRACKPAD_SPEED = "trackpad_speed"
        const val KEY_TRACKPAD_TAP_TO_CLICK = "trackpad_tap_to_click"
        const val KEY_TRACKPAD_TAP_TO_MOVE = "trackpad_tap_to_move"
    }
}
