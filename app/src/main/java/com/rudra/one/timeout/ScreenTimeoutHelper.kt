package com.rudra.one.timeout

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log

/**
 * Helper object managing screen timeout values, formatting, cycling, and system settings interaction.
 */
object ScreenTimeoutHelper {
    private const val TAG = "ScreenTimeoutHelper"
    private const val TILE_SERVICE_CLASS_NAME = "com.rudra.one.service.ScreenTimeoutTileService"

    const val TIMEOUT_15S = 15_000
    const val TIMEOUT_30S = 30_000
    const val TIMEOUT_30M = 1_800_000

    /**
     * Fallback timeout to restore if no original timeout was saved or if the original was 30m.
     */
    const val DEFAULT_FALLBACK_TIMEOUT = TIMEOUT_30S

    const val PREFS_NAME = "screen_timeout_prefs"
    const val KEY_ORIGINAL_TIMEOUT = "original_screen_timeout"

    /**
     * Presets list with only 30m after removing 15s and 30s.
     */
    val PRESET_TIMEOUTS = listOf(TIMEOUT_30M)

    /**
     * Check if the app has permission to write system settings (WRITE_SETTINGS).
     */
    fun hasWriteSettingsPermission(context: Context): Boolean {
        return Settings.System.canWrite(context)
    }

    /**
     * Intent to open the system settings screen allowing user to grant WRITE_SETTINGS permission
     * specifically for this application package.
     */
    fun getManageWriteSettingsIntent(context: Context): Intent {
        return Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Fallback intent to open the general WRITE_SETTINGS screen if package-specific URI fails on some OEMs.
     */
    fun getFallbackWriteSettingsIntent(): Intent {
        return Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Attempts to open the system settings screen to grant WRITE_SETTINGS permission,
     * automatically falling back across package-specific -> general write settings -> device settings.
     */
    fun openWriteSettings(context: Context): Boolean {
        val packageIntent = getManageWriteSettingsIntent(context)
        try {
            context.startActivity(packageIntent)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch package-specific write settings intent, trying general", e)
        }

        val generalIntent = getFallbackWriteSettingsIntent()
        try {
            context.startActivity(generalIntent)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch general write settings intent, trying system settings", e)
        }

        val settingsIntent = Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(settingsIntent)
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch any settings intent", e)
            return false
        }
    }

    /**
     * Read the current system screen off timeout in milliseconds.
     */
    fun getCurrentTimeout(context: Context): Int {
        return try {
            Settings.System.getInt(
                context.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not read SCREEN_OFF_TIMEOUT, defaulting to 30s", e)
            TIMEOUT_30S
        }
    }

    /**
     * Set the system screen off timeout in milliseconds.
     * Returns true if successfully updated, false otherwise.
     * When successful, notifies the Quick Settings tile service to refresh its listening state.
     */
    fun setTimeout(context: Context, timeoutMs: Int): Boolean {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot set timeout: WRITE_SETTINGS permission not granted")
            return false
        }
        val success = try {
            Settings.System.putInt(
                context.contentResolver,
                Settings.System.SCREEN_OFF_TIMEOUT,
                timeoutMs
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set SCREEN_OFF_TIMEOUT to $timeoutMs", e)
            false
        }

        if (success) {
            try {
                TileService.requestListeningState(
                    context,
                    ComponentName(context, TILE_SERVICE_CLASS_NAME)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Failed to request tile listening state", e)
            }
        }

        return success
    }

    /**
     * Saves the original screen timeout before toggling to 30m.
     * Only saves if valid and not already 30m.
     */
    fun saveOriginalTimeout(context: Context, timeoutMs: Int) {
        if (timeoutMs != TIMEOUT_30M && timeoutMs > 0) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_ORIGINAL_TIMEOUT, timeoutMs)
                .apply()
        }
    }

    /**
     * Retrieves the saved original timeout, falling back to [DEFAULT_FALLBACK_TIMEOUT] (30s)
     * if not found, invalid, or equal to 30m.
     */
    fun getOriginalTimeout(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_ORIGINAL_TIMEOUT, -1)
        return if (saved > 0 && saved != TIMEOUT_30M) {
            saved
        } else {
            DEFAULT_FALLBACK_TIMEOUT
        }
    }

    /**
     * Clears the saved original timeout from SharedPreferences.
     */
    fun clearOriginalTimeout(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ORIGINAL_TIMEOUT)
            .apply()
    }

    /**
     * Returns true if 30 minutes screen timeout is currently active.
     */
    fun is30mActive(timeoutMs: Int): Boolean {
        return timeoutMs == TIMEOUT_30M
    }

    /**
     * Legacy alias for [is30mActive].
     */
    fun isExtendedTimeout(ms: Int): Boolean {
        return is30mActive(ms)
    }

    /**
     * Computes the target timeout when toggling:
     * - If currently 30m (active), reverts to the saved original timeout (or [DEFAULT_FALLBACK_TIMEOUT]).
     * - If not 30m (inactive), activates 30m.
     */
    fun getNextToggleTimeout(currentMs: Int, originalMs: Int = DEFAULT_FALLBACK_TIMEOUT): Int {
        return if (is30mActive(currentMs)) {
            if (originalMs > 0 && originalMs != TIMEOUT_30M) {
                originalMs
            } else {
                DEFAULT_FALLBACK_TIMEOUT
            }
        } else {
            TIMEOUT_30M
        }
    }

    /**
     * Computes the next timeout (alias for [getNextToggleTimeout]).
     */
    fun getNextTimeout(currentMs: Int, presets: List<Int> = PRESET_TIMEOUTS): Int {
        return getNextToggleTimeout(currentMs)
    }

    /**
     * Executes the toggle logic:
     * - If currently 30m: reverts to original timeout (or fallback 30s).
     * - If not 30m: saves current timeout as original (if not 30m) and sets to 30m.
     * Returns the new timeout in ms if successful, or null on failure.
     */
    fun toggleTimeout(context: Context): Int? {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot toggle timeout: WRITE_SETTINGS permission not granted")
            return null
        }
        val currentTimeout = getCurrentTimeout(context)
        val targetTimeout: Int
        if (!is30mActive(currentTimeout)) {
            saveOriginalTimeout(context, currentTimeout)
            targetTimeout = TIMEOUT_30M
        } else {
            targetTimeout = getOriginalTimeout(context)
        }

        val success = setTimeout(context, targetTimeout)
        return if (success) targetTimeout else null
    }

    /**
     * Short concise format for Quick Settings tile label / subtitle (e.g., "15s", "30s", "30m").
     */
    fun formatTimeout(ms: Int): String {
        return when {
            ms <= 0 || ms >= 86_400_000 -> "Always On"
            ms < 60_000 -> "${ms / 1_000}s"
            ms % 60_000 == 0 -> "${ms / 60_000}m"
            else -> {
                val mins = ms / 60_000
                val secs = (ms % 60_000) / 1_000
                if (secs == 0) "${mins}m" else "${mins}m ${secs}s"
            }
        }
    }

    /**
     * Verbose human-readable format for UI and accessibility (e.g. "15 seconds", "30 seconds", "30 minutes").
     */
    fun formatTimeoutVerbose(ms: Int): String {
        return when {
            ms <= 0 || ms >= 86_400_000 -> "Always On (Never sleep)"
            ms == TIMEOUT_15S -> "15 seconds"
            ms == TIMEOUT_30S -> "30 seconds"
            ms == TIMEOUT_30M -> "30 minutes"
            ms < 60_000 -> {
                val secs = ms / 1_000
                if (secs == 1) "1 second" else "$secs seconds"
            }
            ms % 60_000 == 0 -> {
                val mins = ms / 60_000
                if (mins == 1) "1 minute" else "$mins minutes"
            }
            else -> {
                val mins = ms / 60_000
                val secs = (ms % 60_000) / 1_000
                val minStr = if (mins == 1) "1 min" else "$mins mins"
                val secStr = if (secs == 1) "1 sec" else "$secs secs"
                "$minStr $secStr"
            }
        }
    }
}
