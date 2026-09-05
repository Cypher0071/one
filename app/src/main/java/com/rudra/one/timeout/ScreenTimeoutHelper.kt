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
     * Standard timeout presets:
     * 15s -> 30s -> 30m
     */
    val PRESET_TIMEOUTS = listOf(
        TIMEOUT_15S,
        TIMEOUT_30S,
        TIMEOUT_30M
    )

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
     * Computes the next timeout when cycling through presets.
     * If current timeout matches a preset, advances to the next one (wraps around).
     * If current timeout is not in presets, picks the next strictly larger preset, or wraps to first.
     */
    fun getNextTimeout(currentMs: Int, presets: List<Int> = PRESET_TIMEOUTS): Int {
        if (presets.isEmpty()) return TIMEOUT_30S

        // If current timeout is negative or 0 (some OEMs use -1 for never), treat as last and wrap to first
        if (currentMs <= 0) {
            return presets.first()
        }

        // If current timeout exactly matches one of the presets
        val currentIndex = presets.indexOf(currentMs)
        if (currentIndex != -1) {
            return presets[(currentIndex + 1) % presets.size]
        }

        // If current timeout is greater than or equal to the largest preset, wrap to first
        val maxPreset = presets.maxOrNull() ?: TIMEOUT_30M
        if (currentMs >= maxPreset) {
            return presets.first()
        }

        // Otherwise find the next preset strictly greater than current
        return presets.firstOrNull { it > currentMs } ?: presets.first()
    }

    /**
     * Returns true if the timeout is extended (>= 30 minutes or Always On),
     * suitable for showing an active/highlighted Quick Settings tile state.
     */
    fun isExtendedTimeout(ms: Int): Boolean {
        return ms >= TIMEOUT_30M || ms <= 0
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
