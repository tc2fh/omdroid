package com.phoshdroid.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.phoshdroid.app.launch.TouchModeRule
import com.phoshdroid.app.proot.ProotService
import com.phoshdroid.app.settings.PhoshdroidPreferences
import com.phoshdroid.app.storage.ShareRule
import com.termux.x11.MainActivity
import java.io.File

class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = "phoshdroid_prefs"
        setPreferencesFromResource(R.xml.omdroid_preferences, rootKey)

        findPreference<Preference>("reset_factory")?.setOnPreferenceClickListener {
            showResetConfirmation()
            true
        }

        // Storage sharing is a tri-state (contract section 10): on by default, auto follows the
        // all-files grant, and off disables ~/Phone. MANAGE_EXTERNAL_STORAGE is only needed for
        // full access, so the system page is opened from here and never from the launch path: a
        // Settings activity started during bootstrap pauses the launcher and the Android 14 BAL
        // guard then skips the hand-over.
        findPreference<ListPreference>(ShareRule.KEY)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { changed, newValue ->
                    (changed as ListPreference).summary = storageSummary(newValue as String)
                    if (newValue != ShareRule.OFF) requestAllFilesAccessIfNeeded()
                    true
                }
            pref.summary = storageSummary(pref.value)
        }

        findPreference<ListPreference>(PhoshdroidPreferences.KEY_DEFAULT_TOUCH_MODE)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    activeX11Activity()?.setTrackpadMode(
                        TouchModeRule.isTrackpadMode(newValue as? String),
                        true,
                    )
                    true
                }
        }

        findPreference<ListPreference>(PhoshdroidPreferences.KEY_TRACKPAD_SPEED)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    activeX11Activity()?.applyTrackpadSpeed(
                        TouchModeRule.resolveSpeedPercent(newValue as? String),
                    )
                    true
                }
        }

        findPreference<SwitchPreferenceCompat>(PhoshdroidPreferences.KEY_TRACKPAD_TAP_TO_CLICK)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    activeX11Activity()?.applyTrackpadTapToClick(
                        TouchModeRule.resolveTapToClick(newValue as? Boolean ?: false),
                    )
                    true
                }
        }

        findPreference<SwitchPreferenceCompat>(PhoshdroidPreferences.KEY_TRACKPAD_TAP_TO_MOVE)?.let { pref ->
            pref.onPreferenceChangeListener =
                Preference.OnPreferenceChangeListener { _, newValue ->
                    activeX11Activity()?.applyTapToMove(newValue as? Boolean ?: false)
                    true
                }
        }
    }

    private fun activeX11Activity(): MainActivity? =
        MainActivity.getInstance()?.takeUnless { it.isFinishing || it.isDestroyed }

    override fun onResume() {
        super.onResume()
        findPreference<ListPreference>(ShareRule.KEY)?.let { pref ->
            pref.summary = storageSummary(pref.value)
        }
        findPreference<SwitchPreferenceCompat>(PhoshdroidPreferences.KEY_KEYBOARD_FOLLOWS_FOCUS)?.let { pref ->
            pref.isChecked = PhoshdroidPreferences(requireContext()).keyboardFollowsFocus
        }
    }

    /** What the mode means right now, including the grant that decides `auto`. */
    private fun storageSummary(mode: String?): String {
        val granted = Environment.isExternalStorageManager()
        val effective = ShareRule.resolve(mode, granted)
        return when {
            effective && granted -> getString(R.string.share_summary_on_granted)
            effective -> getString(R.string.share_summary_on_no_grant)
            ShareRule.normalise(mode) == ShareRule.OFF -> getString(R.string.share_summary_off)
            else -> getString(R.string.share_summary_auto_no_grant)
        }
    }

    private fun requestAllFilesAccessIfNeeded() {
        if (Environment.isExternalStorageManager()) return
        val packageName = requireContext().packageName
        try {
            startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .setData(Uri.parse("package:$packageName")),
            )
        } catch (_: Exception) {
            // Fallback: generic Settings entry for MANAGE_EXTERNAL_STORAGE
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (_: Exception) {
            }
        }
    }

    private fun showResetConfirmation() {
        AlertDialog.Builder(requireContext())
            .setTitle("Reset to Factory")
            .setMessage("This will stop the desktop and re-extract the rootfs. Your changes inside Omarchy will be lost. Continue?")
            .setPositiveButton("Reset") { _, _ ->
                ProotService.stop(requireContext())
                val filesDir = requireContext().filesDir
                File(filesDir, "rootfs/.extraction_complete").delete()
                File(
                    filesDir,
                    "usr/var/lib/proot-distro/installed-rootfs/${ProotService.DISTRO_NAME}",
                ).deleteRecursively()
                val activity = requireActivity()
                activity.startActivity(
                    Intent(activity, LauncherActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra(LauncherActivity.EXTRA_SESSION_RESTART, true)
                    },
                )
                activity.finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
