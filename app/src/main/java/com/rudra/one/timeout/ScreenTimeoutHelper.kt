package com.rudra.one.timeout

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log

/**
 * Helper object managing screen timeout values, formatting, cycling, and system settings interaction.
 *
 * Implements robust OEM compatibility for ColorOS / Realme UI (and other aggressive battery managers):
 * - Explicit active state tracking in SharedPreferences (avoids premature reversion to off state).
 * - Automatic clamping detection & OEM tolerance fallback (e.g. 10m clamping on ColorOS).
 * - Hardware WakeLock holding during active 30m session so screen physically stays awake.
 * - AlarmManager auto-expiration to cleanly restore original timeout after 30 minutes.
 */
object ScreenTimeoutHelper {
    private const val TAG = "ScreenTimeoutHelper"
    private const val TILE_SERVICE_CLASS_NAME = "com.rudra.one.service.ScreenTimeoutTileService"
    private const val REQUEST_CODE_AUTO_EXPIRE = 8842

    const val TIMEOUT_15S = 15_000
    const val TIMEOUT_30S = 30_000
    const val TIMEOUT_10M = 600_000
    const val TIMEOUT_30M = 1_800_000

    /**
     * Fallback timeout to restore if no original timeout was saved or if the original was 30m.
     */
    const val DEFAULT_FALLBACK_TIMEOUT = TIMEOUT_30S

    const val PREFS_NAME = "screen_timeout_prefs"
    const val KEY_ORIGINAL_TIMEOUT = "original_screen_timeout"
    const val KEY_TILE_ACTIVE = "tile_is_active"
    const val KEY_ACTIVATED_AT = "tile_activated_at"
    const val KEY_ACTUAL_TIMEOUT = "tile_actual_timeout"

    /**
     * Presets list with only 30m after removing 15s and 30s.
     */
    val PRESET_TIMEOUTS = listOf(TIMEOUT_30M)

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null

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

        val readBack = getCurrentTimeout(context)
        Log.d(TAG, "setTimeout: requested=$timeoutMs, readBack=$readBack, putIntSuccess=$success")

        if (success) {
            notifyTileService(context)
        }

        return success
    }

    /**
     * Notifies the Quick Settings tile service to refresh its listening state.
     */
    fun notifyTileService(context: Context) {
        try {
            TileService.requestListeningState(
                context,
                ComponentName(context, TILE_SERVICE_CLASS_NAME)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request tile listening state", e)
        }
    }

    /**
     * Saves the original screen timeout before toggling to 30m.
     * Only saves if the tile is not already active, valid, and not extended.
     */
    fun saveOriginalTimeout(context: Context, timeoutMs: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isAlreadyActive = prefs.getBoolean(KEY_TILE_ACTIVE, false)
        if (!isAlreadyActive && timeoutMs > 0 && !is30mActive(timeoutMs)) {
            prefs.edit()
                .putInt(KEY_ORIGINAL_TIMEOUT, timeoutMs)
                .commit()
        }
    }

    /**
     * Retrieves the saved original timeout, falling back to [DEFAULT_FALLBACK_TIMEOUT] (30s)
     * if not found, invalid, or equal to 30m.
     */
    fun getOriginalTimeout(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_ORIGINAL_TIMEOUT, -1)
        return if (saved > 0 && saved != TIMEOUT_30M && saved !in 1_790_000..1_810_000) {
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
            .commit()
    }

    /**
     * Returns true if 30 minutes screen timeout is currently active.
     * Tolerates OEM boundary rounding near 30m (1,800,000 ms).
     */
    fun is30mActive(timeoutMs: Int): Boolean {
        return timeoutMs == TIMEOUT_30M || (timeoutMs in 1_790_000..1_810_000)
    }

    /**
     * Checks if the timeout is extended (either 30m or 10m clamped fallback).
     */
    fun isExtendedTimeout(ms: Int): Boolean {
        return is30mActive(ms) || (ms in 590_000..610_000)
    }

    /**
     * Retrieves the actual timeout applied when active (e.g. 30m or clamped 10m).
     */
    fun getActualAppliedTimeout(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val applied = prefs.getInt(KEY_ACTUAL_TIMEOUT, TIMEOUT_30M)
        return if (applied > 0) applied else TIMEOUT_30M
    }

    /**
     * Checks if the 30m tile session is currently active according to persistent state.
     * If active but expired (> 30m elapsed), automatically restores original timeout and deactivates.
     */
    fun isTileActive(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isActive = prefs.getBoolean(KEY_TILE_ACTIVE, false)
        if (!isActive) {
            val current = getCurrentTimeout(context)
            return is30mActive(current)
        }

        val activatedAt = prefs.getLong(KEY_ACTIVATED_AT, 0L)
        if (activatedAt <= 0L) {
            prefs.edit().putLong(KEY_ACTIVATED_AT, System.currentTimeMillis()).commit()
            return true
        }

        val now = System.currentTimeMillis()
        val elapsed = now - activatedAt
        if (elapsed >= TIMEOUT_30M) {
            Log.i(TAG, "isTileActive: 30m session expired (elapsed=${elapsed}ms); auto-deactivating")
            deactivate(context)
            return false
        } else if (elapsed < -60_000L) {
            prefs.edit().putLong(KEY_ACTIVATED_AT, now).commit()
        }

        return true
    }

    /**
     * Returns the remaining time in milliseconds for the current 30m active session.
     */
    fun getRemainingTimeMs(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_TILE_ACTIVE, false)) return 0L
        val activatedAt = prefs.getLong(KEY_ACTIVATED_AT, 0L)
        val elapsed = System.currentTimeMillis() - activatedAt
        val remaining = TIMEOUT_30M - elapsed
        return if (remaining > 0) remaining else 0L
    }

    /**
     * Activates 30-minute stay awake mode:
     * 1. Captures current timeout as original timeout (if not already extended).
     * 2. Sets persistent active flag and timestamp.
     * 3. Acquires screen WakeLock for 30 minutes to physically guarantee display stays awake.
     * 4. Schedules AlarmManager auto-expiration for 30 minutes.
     * 5. Sets system SCREEN_OFF_TIMEOUT with ColorOS clamping detection and OEM fallback.
     */
    fun activate(context: Context): Int {
        val currentTimeout = getCurrentTimeout(context)
        if (currentTimeout > 0 && !is30mActive(currentTimeout)) {
            saveOriginalTimeout(context, currentTimeout)
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, true)
            .putLong(KEY_ACTIVATED_AT, System.currentTimeMillis())
            .commit()

        // Acquire hardware WakeLock for 30 minutes to guarantee display stays on
        acquireWakeLock(context, TIMEOUT_30M.toLong())

        // Schedule auto-expire exact alarm
        scheduleAutoExpireAlarm(context, TIMEOUT_30M.toLong())

        // Attempt system setting write with clamping & fallback
        var appliedTimeout = TIMEOUT_30M
        if (hasWriteSettingsPermission(context)) {
            setTimeout(context, TIMEOUT_30M)
            val readBack = getCurrentTimeout(context)
            if (readBack in 590_000..610_000) {
                Log.i(TAG, "ColorOS/OEM clamped SCREEN_OFF_TIMEOUT to 10m ($readBack ms)")
                appliedTimeout = readBack
            } else if (readBack != TIMEOUT_30M && readBack !in 1_790_000..1_810_000) {
                Log.w(TAG, "OEM rejected 30m ($TIMEOUT_30M); falling back to 10m ($TIMEOUT_10M)")
                setTimeout(context, TIMEOUT_10M)
                val fallbackReadBack = getCurrentTimeout(context)
                appliedTimeout = if (fallbackReadBack in 590_000..610_000) fallbackReadBack else TIMEOUT_30M
            }
        }
        prefs.edit().putInt(KEY_ACTUAL_TIMEOUT, appliedTimeout).commit()

        notifyTileService(context)
        return TIMEOUT_30M
    }

    /**
     * Deactivates 30-minute stay awake mode:
     * 1. Clears persistent active flags.
     * 2. Releases hardware WakeLock.
     * 3. Cancels auto-expire alarm.
     * 4. Restores user's original screen timeout.
     */
    fun deactivate(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, false)
            .remove(KEY_ACTIVATED_AT)
            .remove(KEY_ACTUAL_TIMEOUT)
            .commit()

        releaseWakeLock()
        cancelAutoExpireAlarm(context)

        val originalTimeout = getOriginalTimeout(context)
        if (hasWriteSettingsPermission(context)) {
            setTimeout(context, originalTimeout)
        }

        notifyTileService(context)
        return originalTimeout
    }

    /**
     * Computes the target timeout when toggling:
     * - If currently 30m (active), reverts to the saved original timeout (or [DEFAULT_FALLBACK_TIMEOUT]).
     * - If not 30m (inactive), activates 30m.
     */
    fun getNextToggleTimeout(currentMs: Int, originalMs: Int = DEFAULT_FALLBACK_TIMEOUT): Int {
        return if (is30mActive(currentMs)) {
            if (originalMs > 0 && originalMs != TIMEOUT_30M && originalMs !in 1_790_000..1_810_000) {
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
     * - If currently active (persistent or system): deactivates and restores original timeout.
     * - If currently inactive: activates 30m, acquires WakeLock, and updates system settings.
     * Returns the new timeout in ms if successful, or null on failure.
     */
    fun toggleTimeout(context: Context): Int? {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot toggle timeout: WRITE_SETTINGS permission not granted")
            return null
        }

        return if (isTileActive(context)) {
            deactivate(context)
        } else {
            activate(context)
        }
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
            ms == TIMEOUT_10M -> "10 minutes"
            ms == TIMEOUT_30M || (ms in 1_790_000..1_810_000) -> "30 minutes"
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

    /**
     * Acquires a screen WakeLock for [durationMs] to physically keep the screen awake.
     */
    @Synchronized
    fun acquireWakeLock(context: Context, durationMs: Long = TIMEOUT_30M.toLong()) {
        try {
            releaseWakeLock()
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                "One:ScreenTimeoutWakeLock"
            )
            lock.setReferenceCounted(false)
            lock.acquire(durationMs)
            wakeLock = lock
            Log.d(TAG, "Screen WakeLock acquired for ${durationMs}ms")
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire screen WakeLock", e)
        }
    }

    /**
     * Releases the active screen WakeLock if held.
     */
    @Synchronized
    fun releaseWakeLock() {
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                    Log.d(TAG, "Screen WakeLock released")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing WakeLock", e)
        } finally {
            wakeLock = null
        }
    }

    /**
     * Re-acquires WakeLock for the remaining active duration if the process was restarted.
     */
    @Synchronized
    fun ensureActiveWakeLock(context: Context) {
        if (wakeLock == null || wakeLock?.isHeld != true) {
            val remaining = getRemainingTimeMs(context)
            if (remaining > 0) {
                acquireWakeLock(context, remaining)
            }
        }
    }

    /**
     * Schedules an AlarmManager alarm to automatically expire the 30m session.
     * Checks canScheduleExactAlarms() on Android 12+ (API 31+) to avoid SecurityException.
     */
    @SuppressLint("ScheduleExactAlarm")
    fun scheduleAutoExpireAlarm(context: Context, delayMs: Long = TIMEOUT_30M.toLong()) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, ScreenTimeoutReceiver::class.java).apply {
                action = ScreenTimeoutReceiver.ACTION_TIMEOUT_EXPIRED
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(context, REQUEST_CODE_AUTO_EXPIRE, intent, flags)
            val triggerAt = System.currentTimeMillis() + delayMs

            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }

            if (canExact) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                }
            }
            Log.d(TAG, "Scheduled auto-expire alarm in ${delayMs}ms (exact=$canExact)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule auto-expire alarm", e)
        }
    }

    /**
     * Validates and repairs active stay-awake state:
     * 1. Confirms session has not expired; deactivates if expired.
     * 2. Re-acquires WakeLock if dropped.
     * 3. Checks if ColorOS / OEM power management reverted SCREEN_OFF_TIMEOUT while panel was dismissed;
     *    if reverted, re-asserts the extended timeout.
     * 4. Ensures auto-expire alarm is scheduled for remaining session duration.
     */
    fun ensureActiveSession(context: Context) {
        if (!isTileActive(context)) return
        val remaining = getRemainingTimeMs(context)
        if (remaining <= 0) {
            deactivate(context)
            return
        }

        ensureActiveWakeLock(context)

        if (hasWriteSettingsPermission(context)) {
            val current = getCurrentTimeout(context)
            val applied = getActualAppliedTimeout(context)
            if (!isExtendedTimeout(current)) {
                Log.i(TAG, "OEM reverted SCREEN_OFF_TIMEOUT to $current ms; re-asserting $applied ms")
                setTimeout(context, applied)
            }
        }

        scheduleAutoExpireAlarm(context, remaining)
    }

    /**
     * Cancels any pending auto-expire alarm.
     */
    fun cancelAutoExpireAlarm(context: Context) {
        try {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(context, ScreenTimeoutReceiver::class.java).apply {
                action = ScreenTimeoutReceiver.ACTION_TIMEOUT_EXPIRED
            }
            val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getBroadcast(context, REQUEST_CODE_AUTO_EXPIRE, intent, flags)
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
                Log.d(TAG, "Cancelled auto-expire alarm")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to cancel auto-expire alarm", e)
        }
    }
}
