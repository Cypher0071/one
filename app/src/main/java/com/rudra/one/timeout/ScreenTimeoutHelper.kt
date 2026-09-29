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
import android.os.SystemClock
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
 *   service holding SCREEN_DIM_WAKE_LOCK). A TileService process is SystemUI-bound and
 *   killable once the QS panel closes, so it must never own the WakeLock itself.
 */
object ScreenTimeoutHelper {
    private const val TAG = "ScreenTimeoutHelper"
    private const val REQUEST_CODE_AUTO_EXPIRE = 8842

    /** Minimum interval between OEM-revert re-assert writes (avoids observe->write storms). */
    const val REASSERT_DEBOUNCE_MS = 3_000L
    const val MAX_REASSERT_ATTEMPTS = 3

    const val TIMEOUT_15S = 15_000
    const val TIMEOUT_30S = 30_000
    const val TIMEOUT_5M = 300_000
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
    const val KEY_ACTIVATED_AT_WALL = "tile_activated_at_wall"
    const val KEY_ACTUAL_TIMEOUT = "tile_actual_timeout"
    const val KEY_REASSERT_FAILURES = "reassert_failures"

    /**
     * True when this session actually changed Settings.System (i.e. an original value was
     * captured). When false, deactivate() must leave the system setting untouched instead of
     * downgrading a genuine user 30m default to 30s.
     */
    const val KEY_SETTING_CHANGED = "tile_changed_setting"

    /**
     * True when this session could not change Settings.System (OEM rejected / no
     * WRITE_SETTINGS). Keep-awake still runs via [ScreenStayAwakeService]. Skip
     * Settings re-assert; never kill the session for a Settings write failure.
     */
    const val KEY_WAKELOCK_ONLY = "tile_wakelock_only"

    /**
     * Single-preset list kept for tests ([getNextTimeout]/[getNextToggleTimeout]) and
     * future multi-preset cycling. Production toggle currently always targets 30m
     * (with 10m OEM-clamp fallback in [activate]); no prod callers cycle this list
     * yet. DO NOT delete — ScreenTimeoutLogicTest covers these helpers.
     */
    val PRESET_TIMEOUTS = listOf(TIMEOUT_30M)

    @Volatile
    private var lastReassertAtMs: Long = 0L

    @Volatile
    var reassertFailureCount: Int = 0
        private set

    /**
     * Read persisted reassert failure count, capped to [MAX_REASSERT_ATTEMPTS].
     * Persisted so exponential backoff in [ensureActiveSession] survives process death
     * instead of resetting to 0 and causing a reassert storm.
     */
    private fun getPersistedFailureCount(context: Context): Int {
        return try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_REASSERT_FAILURES, reassertFailureCount)
                .coerceIn(0, MAX_REASSERT_ATTEMPTS)
        } catch (e: Exception) {
            reassertFailureCount.coerceIn(0, MAX_REASSERT_ATTEMPTS)
        }
    }

    private fun setPersistedFailureCount(context: Context, count: Int) {
        val capped = count.coerceIn(0, MAX_REASSERT_ATTEMPTS)
        reassertFailureCount = capped
        try {
            // apply(): async flush avoids main-thread jank; in-memory value is updated
            // synchronously above so same-process reads are immediately consistent.
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_REASSERT_FAILURES, capped)
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist reassert failure count", e)
        }
    }

    /**
     * Check if Power Save Mode (Battery Saver) is enabled on the device.
     */
    fun isPowerSaveMode(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isPowerSaveMode
    }

    /**
     * Verifies whether an actual read-back timeout matches the requested timeout,
     * accounting for standard OEM rounding and tolerance ranges.
     */
    fun isTimeoutVerified(requested: Int, actual: Int): Boolean {
        return when {
            is30mActive(requested) -> is30mActive(actual)
            requested == TIMEOUT_10M || (requested in 590_000..610_000) -> actual in 590_000..610_000
            else -> actual == requested || Math.abs(actual - requested) < 1_000
        }
    }

    /**
     * True when [actual] is a Realme/ColorOS clamp of [requested] (30m→10m/5m, 10m→5m).
     * These are successful writes, not permission failures.
     */
    fun isOemClampOf(requested: Int, actual: Int): Boolean {
        return when {
            is30mActive(requested) -> is10mActive(actual) || is5mActive(actual)
            requested == TIMEOUT_10M || (requested in 590_000..610_000) -> is5mActive(actual)
            else -> false
        }
    }

    /**
     * True when a Settings write should be treated as accepted: exact/rounded match
     * or a known OEM clamp of the requested value.
     */
    fun isWriteAccepted(requested: Int, actual: Int): Boolean {
        return isTimeoutVerified(requested, actual) || isOemClampOf(requested, actual)
    }

    /**
     * Resolves which timeout Settings.System actually holds after the 30m/10m writes.
     *
     * Accepts:
     * - verified 30m (incl. OEM rounding) when the 30m write reported success
     * - OEM clamp of 30m to 10m or 5m, even when the success flag is false
     *   (ColorOS often returns putInt=true then silently stores 10m)
     * - verified 10m fallback write
     * - OEM clamp of 10m to 5m
     *
     * A non-extended read-back (15s/30s) always yields null. The caller then
     * still starts a 30m WakeLock session — Settings is best-effort.
     */
    fun resolveAppliedTimeout(
        success30m: Boolean,
        readBack30m: Int,
        success10m: Boolean,
        readBack10m: Int
    ): Int? {
        if (success30m && isTimeoutVerified(TIMEOUT_30M, readBack30m)) {
            return readBack30m
        }
        if (isOemClampOf(TIMEOUT_30M, readBack30m)) {
            return readBack30m
        }
        if (success10m && isTimeoutVerified(TIMEOUT_10M, readBack10m)) {
            return readBack10m
        }
        if (isOemClampOf(TIMEOUT_10M, readBack10m)) {
            return readBack10m
        }
        return null
    }

    /**
     * Calculates remaining session duration using monotonic elapsed time, falling back to
     * wall-clock tracking across device reboot events.
     */
    fun calculateRemainingTime(
        nowElapsed: Long,
        activatedAtElapsed: Long,
        nowWall: Long = 0L,
        activatedAtWall: Long = 0L,
        totalDurationMs: Long = TIMEOUT_30M.toLong()
    ): Long {
        if (activatedAtElapsed <= 0L) return 0L
        val elapsed = nowElapsed - activatedAtElapsed
        if (elapsed in 0L until totalDurationMs) {
            return totalDurationMs - elapsed
        }
        if (elapsed < 0L && nowWall > 0L && activatedAtWall > 0L) {
            val wallElapsed = nowWall - activatedAtWall
            if (wallElapsed in 0L until totalDurationMs) {
                return totalDurationMs - wallElapsed
            }
        }
        return 0L
    }

    /**
     * Calculates backoff debounce time between re-assertion attempts.
     */
    fun getReassertDebounceMs(failureCount: Int): Long {
        val shift = failureCount.coerceIn(0, 4)
        return REASSERT_DEBOUNCE_MS * (1 shl shift)
    }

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
     * Returns true if the write is accepted (exact/rounded match or OEM clamp).
     *
     * Does not sleep the caller thread: QS tile clicks run on the main thread, and
     * a 300ms stall was racing SystemUI. One extra immediate re-read covers a stale
     * first snapshot; [activate] still starts the WakeLock session if this returns false.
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
        if (!putSuccess) {
            // ColorOS sometimes reports false then still stores a clamped value.
            val anyway = getCurrentTimeout(context)
            if (isWriteAccepted(timeoutMs, anyway)) {
                Log.i(TAG, "setTimeout: putInt=false but read-back $anyway accepted for $timeoutMs")
                return true
            }
            return false
        }

        var readBack = getCurrentTimeout(context)
        var accepted = isWriteAccepted(requested = timeoutMs, actual = readBack)
        if (!accepted) {
            readBack = getCurrentTimeout(context)
            accepted = isWriteAccepted(requested = timeoutMs, actual = readBack)
        }
        Log.d(TAG, "setTimeout: requested=$timeoutMs, readBack=$readBack, putIntSuccess=$putSuccess, accepted=$accepted")
        return accepted
    }

    /**
     * Whether an unverified write should be re-verified once because the latest read-back
     * already holds the requested value or a known OEM clamp of it.
     */
    fun shouldReverifyWrite(success: Boolean, readBack: Int, requested: Int): Boolean {
        return !success && isWriteAccepted(requested, readBack)
    }

    /**
     * Whether the 10m OEM-clamp fallback write should be attempted: only when 30m neither
     * succeeded nor is already visible in the system. A visible 10m means the device sits on
     * a clamped/pre-existing value — the strict path resolves that to null rather than
     * claiming it (see [resolveAppliedTimeout]).
     */
    fun shouldAttempt10mFallback(success30m: Boolean, readBack30m: Int): Boolean {
        return !success30m && !is30mActive(readBack30m) && readBack30m !in 590_000..610_000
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
            // apply() to avoid main-thread jank; no immediate synchronous read-back
            // of these keys in the same call requires commit() durability.
            prefs.edit()
                .putInt(KEY_ORIGINAL_TIMEOUT, timeoutMs)
                .putBoolean(KEY_SETTING_CHANGED, true)
                .apply()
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
        // apply() to avoid main-thread jank; callers never require synchronous
        // disk durability for these keys.
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ORIGINAL_TIMEOUT)
            .putBoolean(KEY_SETTING_CHANGED, false)
            .apply()
    }

    /**
     * Returns true if 30 minutes screen timeout is currently active.
     * Tolerates OEM boundary rounding near 30m (1,800,000 ms).
     */
    fun is30mActive(timeoutMs: Int): Boolean {
        return timeoutMs == TIMEOUT_30M || (timeoutMs in 1_790_000..1_810_000)
    }

    fun is10mActive(timeoutMs: Int): Boolean {
        return timeoutMs == TIMEOUT_10M || (timeoutMs in 590_000..610_000)
    }

    fun is5mActive(timeoutMs: Int): Boolean {
        return timeoutMs == TIMEOUT_5M || (timeoutMs in 290_000..310_000)
    }

    /**
     * Checks if the timeout is an extended session value (30m or OEM-clamped 10m).
     * 5m is a normal Realme user default, not a session value, so it is excluded
     * here: activate() must still save and restore a genuine 5m default.
     */
    fun isExtendedTimeout(ms: Int): Boolean {
        return is30mActive(ms) || is10mActive(ms)
    }

    /**
     * Retrieves the actual timeout applied when active (e.g. 30m or clamped 10m).
     * Guarantees that only extended timeouts (30m or clamped 10m) are returned; falls back
     * to [TIMEOUT_30M] if SharedPreferences holds an invalid or non-extended value (e.g. 15s).
     */
    fun getActualAppliedTimeout(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val applied = prefs.getInt(KEY_ACTUAL_TIMEOUT, TIMEOUT_30M)
        return if (isExtendedTimeout(applied)) applied else TIMEOUT_30M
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
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val activatedAtWall = prefs.getLong(KEY_ACTIVATED_AT_WALL, 0L)

        val remaining = calculateRemainingTime(
            nowElapsed = nowElapsed,
            activatedAtElapsed = activatedAt,
            nowWall = nowWall,
            activatedAtWall = activatedAtWall
        )

        if (remaining <= 0L) {
            Log.i(TAG, "isTileActive: 30m session expired or invalid; auto-deactivating")
            deactivate(context)
            return false
        }

        // If a reboot occurred but session is still valid, realign KEY_ACTIVATED_AT with current monotonic clock
        val elapsedMonotonic = nowElapsed - activatedAt
        if (elapsedMonotonic < 0L && activatedAtWall > 0L) {
            val wallElapsed = nowWall - activatedAtWall
            // apply() to avoid main-thread jank in this side-effect read path.
            prefs.edit().putLong(KEY_ACTIVATED_AT, nowElapsed - wallElapsed).apply()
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
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val activatedAtWall = prefs.getLong(KEY_ACTIVATED_AT_WALL, 0L)

        return calculateRemainingTime(
            nowElapsed = nowElapsed,
            activatedAtElapsed = activatedAt,
            nowWall = nowWall,
            activatedAtWall = activatedAtWall
        )
    }

    /**
     * Activates 30-minute stay awake mode.
     *
     * Settings.System is best-effort. The physical keep-awake guarantee is always
     * [ScreenStayAwakeService] (SCREEN_DIM_WAKE_LOCK) plus a 30m auto-expire alarm.
     * A rejected or clamped Settings write no longer aborts the session: that was the
     * QS tile "Failed to update screen timeout. Check permissions." false negative
     * when ColorOS stored 10m instead of 30m, or ignored the write entirely.
     *
     * The only hard failure is Battery Saver, which fights both Settings and WakeLocks.
     *
     * @return the session timeout (always [TIMEOUT_30M] for remaining-time), or null
     * only when Battery Saver is on.
     */
    fun activate(context: Context, manageService: Boolean = true): Int? {
        if (isPowerSaveMode(context)) {
            Log.w(TAG, "Cannot activate: Battery Saver (Power Save Mode) is active")
            return null
        }

        // Already active (e.g. double-tap): just ensure everything is intact.
        if (isTileActive(context)) {
            ensureActiveSession(context, allowServiceStart = manageService)
            return TIMEOUT_30M
        }

        val currentTimeout = getCurrentTimeout(context)
        if (currentTimeout > 0 && !isExtendedTimeout(currentTimeout)) {
            saveOriginalTimeout(context, currentTimeout)
        } else {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SETTING_CHANGED, false)
                .apply()
        }

        var success30m = false
        var readBack30m = currentTimeout
        var success10m = false
        var readBack10m = currentTimeout

        if (hasWriteSettingsPermission(context)) {
            success30m = setTimeout(context, TIMEOUT_30M)
            readBack30m = getCurrentTimeout(context)
            if (shouldReverifyWrite(success30m, readBack30m, TIMEOUT_30M)) {
                Log.i(TAG, "30m read-back already accepted ($readBack30m ms); re-verifying once")
                success30m = setTimeout(context, TIMEOUT_30M)
                readBack30m = getCurrentTimeout(context)
            }

            readBack10m = readBack30m
            if (shouldAttempt10mFallback(success30m, readBack30m)) {
                Log.w(TAG, "OEM rejected 30m ($TIMEOUT_30M, now $readBack30m); attempting 10m fallback ($TIMEOUT_10M)")
                success10m = setTimeout(context, TIMEOUT_10M)
                readBack10m = getCurrentTimeout(context)
                if (shouldReverifyWrite(success10m, readBack10m, TIMEOUT_10M)) {
                    Log.i(TAG, "10m read-back already accepted ($readBack10m ms); re-verifying once")
                    success10m = setTimeout(context, TIMEOUT_10M)
                    readBack10m = getCurrentTimeout(context)
                }
            }
        } else {
            Log.i(TAG, "WRITE_SETTINGS not granted; activating WakeLock-only 30m session")
        }

        val settingsApplied = resolveAppliedTimeout(
            success30m = success30m,
            readBack30m = readBack30m,
            success10m = success10m,
            readBack10m = readBack10m
        )
        val wakelockOnly = settingsApplied == null
        if (wakelockOnly) {
            Log.i(TAG, "Settings.System did not accept an extended timeout (current=$readBack10m ms); continuing with WakeLock-only session")
            clearOriginalTimeout(context)
        }

        val reassertTarget = settingsApplied ?: TIMEOUT_30M
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, true)
            .putLong(KEY_ACTIVATED_AT, nowElapsed)
            .putLong(KEY_ACTIVATED_AT_WALL, nowWall)
            .putInt(KEY_ACTUAL_TIMEOUT, reassertTarget)
            .putBoolean(KEY_WAKELOCK_ONLY, wakelockOnly)
            .apply()

        setPersistedFailureCount(context, 0)
        lastReassertAtMs = nowElapsed

        // Session length is always 30m. A 10m Settings clamp must not expire the
        // WakeLock session at 10m.
        scheduleAutoExpireAlarm(context, TIMEOUT_30M.toLong())

        if (manageService) {
            startStayAwakeService(context)
        }

        notifyTileService(context)
        return TIMEOUT_30M
    }

    /**
     * Deactivates 30-minute stay awake mode:
     * 1. Clears persistent active flags.
     * 2. Stops the keep-awake foreground service (releases its WakeLock).
     * 3. Cancels auto-expire alarm.
     * 4. Restores user's original screen timeout, but only if this session changed it.
     *    The restore write is verified via read-back; if the saver/OEM blocks it and
     *    the system is still extended, the failure is logged and the actual current
     *    value is returned (never falsely claiming the restore succeeded). No retry
     *    loop — single attempt plus verification.
     *
     * @return the restored timeout, or the actual current timeout when restore failed
     * or nothing was changed.
     */
    fun deactivate(context: Context): Int {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedOriginal = getSavedOriginalOrNull(context)
        // apply() to avoid main-thread jank; no same-call synchronous read requires commit().
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, false)
            .remove(KEY_ACTIVATED_AT)
            .remove(KEY_ACTIVATED_AT_WALL)
            .remove(KEY_ACTUAL_TIMEOUT)
            .putBoolean(KEY_WAKELOCK_ONLY, false)
            .apply()

        setPersistedFailureCount(context, 0)
        stopStayAwakeService(context)
        cancelAutoExpireAlarm(context)

        val restored: Int = if (savedOriginal != null && hasWriteSettingsPermission(context)) {
            val writeOk = setTimeout(context, savedOriginal)
            // Single read-back verification (no infinite loop): saver/OEM may block the
            // restore write and strand the extended value.
            val current = getCurrentTimeout(context)
            if (writeOk && isTimeoutVerified(savedOriginal, current)) {
                savedOriginal
            } else {
                if (isExtendedTimeout(current)) {
                    Log.e(TAG, "deactivate: restore to $savedOriginal failed (still extended at $current ms); not claiming restored")
                } else if (!isTimeoutVerified(savedOriginal, current)) {
                    Log.w(TAG, "deactivate: restore to $savedOriginal unverified (current=$current ms)")
                }
                current
            }
        } else {
            savedOriginal ?: getCurrentTimeout(context)
        }
        clearOriginalTimeout(context)

        notifyTileService(context)
        return restored
    }

    /**
     * Computes the target timeout when toggling:
     * - If currently 30m (active), reverts to the saved original timeout (or [DEFAULT_FALLBACK_TIMEOUT]).
     * - If not 30m (inactive), activates 30m.
     *
     * Kept for tests and future multi-preset cycling ([PRESET_TIMEOUTS]); no prod
     * callers use this yet (production toggle goes through [toggleTimeout]/[activate]).
     * DO NOT delete — covered by ScreenTimeoutLogicTest.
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
     *
     * Kept for tests and future multi-preset cycling ([PRESET_TIMEOUTS]); no prod
     * callers use this yet. DO NOT delete — covered by ScreenTimeoutLogicTest.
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
     * Uses monotonic elapsed time [AlarmManager.ELAPSED_REALTIME_WAKEUP].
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
            val triggerAt = SystemClock.elapsedRealtime() + delayMs

            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }

            if (canExact) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            }
            Log.d(TAG, "Scheduled auto-expire alarm in ${delayMs}ms using ELAPSED_REALTIME_WAKEUP (exact=$canExact)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to schedule auto-expire alarm", e)
        }
    }

    /**
     * Validates and repairs active stay-awake state:
     * 1. Confirms session has not expired; deactivates if expired.
     * 2. If Battery Saver (Power Save Mode) is active, deactivates to prevent fighting the OS.
     * 3. Re-attaches the keep-awake foreground service when [allowServiceStart] is true
     *    (user-visible contexts only).
     * 4. Checks if ColorOS / OEM power management reverted SCREEN_OFF_TIMEOUT while the panel
     *    was dismissed; if reverted, re-asserts the extended timeout with exponential backoff
     *    and bounded retries (caps at [MAX_REASSERT_ATTEMPTS] to prevent infinite loops).
     * 5. Ensures auto-expire alarm is scheduled for remaining session duration.
     */
    fun ensureActiveSession(context: Context, allowServiceStart: Boolean = false) {
        if (!isTileActive(context)) return

        if (isPowerSaveMode(context)) {
            Log.i(TAG, "Power Save Mode active during ensureActiveSession; deactivating")
            deactivate(context)
            return
        }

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

        val wakelockOnly = try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_WAKELOCK_ONLY, false)
        } catch (_: Exception) {
            false
        }

        if (hasWriteSettingsPermission(context) && !wakelockOnly) {
            // Restore backoff state across process death so a restart does not reset
            // the failure count to 0 and cause a reassert storm.
            setPersistedFailureCount(context, getPersistedFailureCount(context))
            val now = SystemClock.elapsedRealtime()
            val debounce = getReassertDebounceMs(reassertFailureCount)
            if (now - lastReassertAtMs >= debounce) {
                val current = getCurrentTimeout(context)
                val applied = getActualAppliedTimeout(context)
                if (!isExtendedTimeout(current)) {
                    Log.i(TAG, "OEM reverted SCREEN_OFF_TIMEOUT to $current ms; re-asserting $applied ms (attempt ${reassertFailureCount + 1})")
                    lastReassertAtMs = now
                    val success = setTimeout(context, applied)
                    val readBack = getCurrentTimeout(context)
                    if (success || isExtendedTimeout(readBack) || isOemClampOf(applied, readBack)) {
                        setPersistedFailureCount(context, 0)
                        if (isExtendedTimeout(readBack) || isOemClampOf(applied, readBack)) {
                            val verifiedApplied = when {
                                is30mActive(readBack) -> readBack
                                is10mActive(readBack) -> readBack
                                else -> applied
                            }
                            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit()
                                .putInt(KEY_ACTUAL_TIMEOUT, verifiedApplied)
                                .apply()
                        }
                        notifyTileService(context)
                    } else {
                        val next = (reassertFailureCount + 1).coerceIn(0, MAX_REASSERT_ATTEMPTS)
                        setPersistedFailureCount(context, next)
                        Log.w(TAG, "Re-assertion of $applied ms failed (readBack=$readBack, failures=$reassertFailureCount)")
                        if (reassertFailureCount >= MAX_REASSERT_ATTEMPTS) {
                            // Stop fighting Settings. WakeLock session stays alive.
                            Log.w(TAG, "Max Settings re-assertion attempts reached; continuing WakeLock-only")
                            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit()
                                .putBoolean(KEY_WAKELOCK_ONLY, true)
                                .apply()
                        }
                    }
                } else {
                    setPersistedFailureCount(context, 0)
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
