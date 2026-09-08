package com.rudra.one.timeout

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.TileService
import android.util.Log
import com.rudra.one.service.ScreenTimeoutTileService

/**
 * Helper object managing screen timeout values, formatting, cycling, and system settings interaction.
 *
 * Realme UI 7 / ColorOS (Oppo/Realme/OnePlus) facts that shape this implementation:
 * - Display & brightness > Auto screen off ladder is 15s, 30s, 1m, 2m, 5m, 10m, 30m (30m max).
 *   Writing Settings.System.SCREEN_OFF_TIMEOUT with WRITE_SETTINGS is the supported path.
 * - The setting can be silently reverted by Battery Saver / power management, so the active
 *   session is re-asserted (throttled) from TileService/ContentObserver/receivers.
 * - The physical keep-awake guarantee is owned by [ScreenStayAwakeService] (a foreground
 *   service holding SCREEN_BRIGHT_WAKE_LOCK). A TileService process is SystemUI-bound and
 *   killable once the QS panel closes, so it must never own the WakeLock itself.
 */
object ScreenTimeoutHelper {
    private const val TAG = "ScreenTimeoutHelper"
    private const val REQUEST_CODE_AUTO_EXPIRE = 8842

    /** Minimum interval between OEM-revert re-assert writes (avoids observe->write storms). */
    private const val REASSERT_DEBOUNCE_MS = 3_000L

    const val TIMEOUT_15S = 15_000
    const val TIMEOUT_30S = 30_000
    const val TIMEOUT_10M = 600_000
    const val TIMEOUT_30M = 1_800_000

    /**
     * Fallback timeout to restore if no original timeout was saved (e.g. fresh install where
     * the session was started while the system was already at 30m).
     */
    const val DEFAULT_FALLBACK_TIMEOUT = TIMEOUT_30S

    const val PREFS_NAME = "screen_timeout_prefs"
    const val KEY_ORIGINAL_TIMEOUT = "original_screen_timeout"
    const val KEY_TILE_ACTIVE = "tile_is_active"
    const val KEY_ACTIVATED_AT = "tile_activated_at"
    const val KEY_ACTUAL_TIMEOUT = "tile_actual_timeout"

    /**
     * True when this session actually changed Settings.System (i.e. an original value was
     * captured). When false, deactivate() must leave the system setting untouched instead of
     * downgrading a genuine user 30m default to 30s.
     */
    const val KEY_SETTING_CHANGED = "tile_changed_setting"

    /**
     * Presets list with only 30m after removing 15s and 30s.
     */
    val PRESET_TIMEOUTS = listOf(TIMEOUT_30M)

    @Volatile
    private var lastReassertAtMs: Long = 0L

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
     * Returns true only if the value was verified via read-back; this keeps callers honest
     * on OEMs that clamp or reject the requested value.
     */
    fun setTimeout(context: Context, timeoutMs: Int): Boolean {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot set timeout: WRITE_SETTINGS permission not granted")
            return false
        }
        val putSuccess = try {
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
        val verified = putSuccess && readBack == timeoutMs
        Log.d(TAG, "setTimeout: requested=$timeoutMs, readBack=$readBack, putIntSuccess=$putSuccess, verified=$verified")

        if (verified) {
            notifyTileService(context)
        }

        return verified
    }

    /**
     * Notifies the Quick Settings tile service to refresh its listening state.
     */
    fun notifyTileService(context: Context) {
        try {
            TileService.requestListeningState(
                context,
                ComponentName(context, ScreenTimeoutTileService::class.java)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to request tile listening state", e)
        }
    }

    /**
     * Saves the original screen timeout before toggling to 30m.
     * Only saves if the tile is not already active, valid, and not extended.
     * Records [KEY_SETTING_CHANGED] so deactivate() knows a restore is owed.
     */
    fun saveOriginalTimeout(context: Context, timeoutMs: Int) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isAlreadyActive = prefs.getBoolean(KEY_TILE_ACTIVE, false)
        if (!isAlreadyActive && timeoutMs > 0 && !isExtendedTimeout(timeoutMs)) {
            prefs.edit()
                .putInt(KEY_ORIGINAL_TIMEOUT, timeoutMs)
                .putBoolean(KEY_SETTING_CHANGED, true)
                .commit()
        }
    }

    /**
     * Saved original timeout, or null when this session never changed the system setting
     * (e.g. system was already at 30m when activated).
     */
    fun getSavedOriginalOrNull(context: Context): Int? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_SETTING_CHANGED, false)) return null
        val saved = prefs.getInt(KEY_ORIGINAL_TIMEOUT, -1)
        return if (saved > 0) saved else null
    }

    /**
     * Retrieves the saved original timeout, falling back to [DEFAULT_FALLBACK_TIMEOUT] (30s)
     * if not found or invalid. Prefer [getSavedOriginalOrNull] for restore decisions.
     */
    fun getOriginalTimeout(context: Context): Int {
        return getSavedOriginalOrNull(context) ?: DEFAULT_FALLBACK_TIMEOUT
    }

    /**
     * Clears the saved original timeout from SharedPreferences.
     */
    fun clearOriginalTimeout(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ORIGINAL_TIMEOUT)
            .putBoolean(KEY_SETTING_CHANGED, false)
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
     * This is intentionally prefs-driven (not system-driven): a user whose genuine system
     * default is 30m must still see an Inactive tile until they start a session.
     * If active but expired (> 30m elapsed), automatically restores and deactivates.
     */
    fun isTileActive(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val isActive = prefs.getBoolean(KEY_TILE_ACTIVE, false)
        if (!isActive) return false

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
     * 3. Starts [ScreenStayAwakeService] (foreground service owning the WakeLock) when
     *    [manageService] is true (user-visible entry points only; never from boot/receivers).
     * 4. Schedules AlarmManager auto-expiration for 30 minutes.
     * 5. Sets system SCREEN_OFF_TIMEOUT with ColorOS clamping detection and OEM fallback.
     *
     * @return the actually-applied timeout (30m, or clamped 10m on restrictive OEMs).
     */
    fun activate(context: Context, manageService: Boolean = true): Int {
        // Already active (e.g. double-tap): just ensure everything is intact.
        if (isTileActive(context)) {
            ensureActiveSession(context, allowServiceStart = manageService)
            return getActualAppliedTimeout(context)
        }

        val currentTimeout = getCurrentTimeout(context)
        if (currentTimeout > 0 && !isExtendedTimeout(currentTimeout)) {
            saveOriginalTimeout(context, currentTimeout)
        } else {
            // System already extended: nothing to restore later.
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SETTING_CHANGED, false)
                .commit()
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, true)
            .putLong(KEY_ACTIVATED_AT, System.currentTimeMillis())
            .commit()

        // Schedule auto-expire exact alarm (inexact fallback when permission is missing).
        scheduleAutoExpireAlarm(context, TIMEOUT_30M.toLong())

        // Start the foreground keep-awake service before touching the setting so the
        // physical guarantee exists even if the Settings write is throttled.
        if (manageService) {
            startStayAwakeService(context)
        }

        // Attempt system setting write with clamping & fallback.
        var appliedTimeout = TIMEOUT_30M
        if (hasWriteSettingsPermission(context)) {
            if (setTimeout(context, TIMEOUT_30M)) {
                appliedTimeout = TIMEOUT_30M
            } else {
                val readBack = getCurrentTimeout(context)
                if (readBack in 590_000..610_000) {
                    Log.i(TAG, "ColorOS/OEM clamped SCREEN_OFF_TIMEOUT to 10m ($readBack ms)")
                    appliedTimeout = readBack
                } else {
                    Log.w(TAG, "OEM rejected 30m ($TIMEOUT_30M, now $readBack); falling back to 10m ($TIMEOUT_10M)")
                    appliedTimeout = if (setTimeout(context, TIMEOUT_10M)) {
                        TIMEOUT_10M
                    } else {
                        // Neither write verified: keep whatever the system actually holds so
                        // the tile, prefs, and toast never claim a value that isn't real.
                        getCurrentTimeout(context).takeIf { it > 0 } ?: TIMEOUT_30M
                    }
                }
            }
        }
        prefs.edit().putInt(KEY_ACTUAL_TIMEOUT, appliedTimeout).commit()

        notifyTileService(context)
        return appliedTimeout
    }

    /**
     * Deactivates 30-minute stay awake mode:
     * 1. Clears persistent active flags.
     * 2. Stops the keep-awake foreground service (releases its WakeLock).
     * 3. Cancels auto-expire alarm.
     * 4. Restores user's original screen timeout, but only if this session changed it.
     *
     * @return the restored timeout, or the untouched current timeout when nothing was changed.
     */
    fun deactivate(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedOriginal = getSavedOriginalOrNull(context)
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, false)
            .remove(KEY_ACTIVATED_AT)
            .remove(KEY_ACTUAL_TIMEOUT)
            .commit()

        stopStayAwakeService(context)
        cancelAutoExpireAlarm(context)

        val restored: Int = if (savedOriginal != null && hasWriteSettingsPermission(context)) {
            if (setTimeout(context, savedOriginal)) savedOriginal else getCurrentTimeout(context)
        } else {
            if (savedOriginal != null) savedOriginal else getCurrentTimeout(context)
        }
        clearOriginalTimeout(context)

        notifyTileService(context)
        return restored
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
     * - If currently active (persistent session): deactivates and restores original timeout.
     * - If currently inactive: activates 30m, starts the keep-awake service, and updates settings.
     * Returns the new timeout in ms if successful, or null on failure.
     */
    fun toggleTimeout(context: Context, manageService: Boolean = true): Int? {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot toggle timeout: WRITE_SETTINGS permission not granted")
            return null
        }

        return if (isTileActive(context)) {
            deactivate(context)
        } else {
            activate(context, manageService)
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
     * Starts the keep-awake foreground service. Must only be called from user-visible
     * entry points (tile tap after unlock, in-app button, service action). Background
     * callers (boot, app cold start, alarm receiver) must pass allowServiceStart=false
     * and use [ensureActiveSession] instead, or the system throws
     * ForegroundServiceStartNotAllowedException on Android 12+.
     */
    fun startStayAwakeService(context: Context) {
        try {
            val app = context.applicationContext
            val intent = Intent(app, ScreenStayAwakeService::class.java).apply {
                action = ScreenStayAwakeService.ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(intent)
            } else {
                app.startService(intent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not start stay-awake service (setting-only mode)", e)
        }
    }

    /**
     * Stops the keep-awake foreground service. stopService is always safe, including
     * from background contexts.
     */
    fun stopStayAwakeService(context: Context) {
        try {
            context.applicationContext.stopService(Intent(context.applicationContext, ScreenStayAwakeService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "Could not stop stay-awake service", e)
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
     * 2. Re-attaches the keep-awake foreground service when [allowServiceStart] is true
     *    (user-visible contexts only).
     * 3. Checks if ColorOS / OEM power management reverted SCREEN_OFF_TIMEOUT while the panel
     *    was dismissed; if reverted, re-asserts the extended timeout (throttled to
     *    [REASSERT_DEBOUNCE_MS] to avoid observe->write storms).
     * 4. Ensures auto-expire alarm is scheduled for remaining session duration.
     */
    fun ensureActiveSession(context: Context, allowServiceStart: Boolean = false) {
        if (!isTileActive(context)) return
        val remaining = getRemainingTimeMs(context)
        if (remaining <= 0) {
            deactivate(context)
            return
        }

        if (allowServiceStart && !ScreenStayAwakeService.isRunning) {
            startStayAwakeService(context)
        } else if (ScreenStayAwakeService.isRunning) {
            ScreenStayAwakeService.refresh(context)
        }

        if (hasWriteSettingsPermission(context)) {
            val now = System.currentTimeMillis()
            if (now - lastReassertAtMs >= REASSERT_DEBOUNCE_MS) {
                val current = getCurrentTimeout(context)
                val applied = getActualAppliedTimeout(context)
                if (!isExtendedTimeout(current)) {
                    Log.i(TAG, "OEM reverted SCREEN_OFF_TIMEOUT to $current ms; re-asserting $applied ms")
                    lastReassertAtMs = now
                    setTimeout(context, applied)
                }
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
