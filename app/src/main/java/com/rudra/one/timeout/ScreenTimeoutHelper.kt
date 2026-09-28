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

    /**
     * Bounded read-back retries inside [setTimeout] when the first immediate verification
     * fails. Realme/ColorOS can apply Settings writes asynchronously, so one stale read must
     * not declare failure. Happy path (first read verifies) performs zero extra reads.
     * Worst-case added latency is ATTEMPTS * DELAY (failure path only — never on success).
     */
    const val VERIFY_REREAD_ATTEMPTS = 3
    const val VERIFY_REREAD_DELAY_MS = 100L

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
     * Resolves which extended timeout was actually applied based on 30m and 10m attempts.
     *
     * Only accepts a read-back value when the corresponding write reported success AND
     * the read-back verifies via [isTimeoutVerified]/[is30mActive]. This prevents
     * false positives where the system happened to already hold an extended value
     * (e.g. user's genuine 10m default) while both writes actually failed.
     *
     * In particular: if both [success30m] and [success10m] are false, returns null even
     * when a read-back equals 10m — a failed 30m write must not claim the user's
     * pre-existing 10m default as an applied session value. Likewise a non-extended
     * read-back (e.g. 15s) always yields null even when a success flag is
     * mistakenly true.
     *
     * Returns the verified read-back (30m incl. OEM rounding, or clamped 10m) or null
     * if neither extended timeout could be confirmed as applied.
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
        if (success10m && isTimeoutVerified(TIMEOUT_10M, readBack10m)) {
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
     * Returns true if successfully written and verified against system settings, false otherwise.
     *
     * A failing first verification is followed by bounded re-reads before concluding failure:
     * Realme/ColorOS can apply the write asynchronously, and a single stale read-back once
     * caused a false "Failed..." toast from the QS tile while the value had actually applied
     * (the in-app retry then trivially succeeded). The happy path is untouched — zero extra
     * reads and zero added latency when the first read verifies.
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
            return false
        }

        var readBack = getCurrentTimeout(context)
        var verified = isTimeoutVerified(requested = timeoutMs, actual = readBack)
        var rereads = 0
        while (!verified && rereads < VERIFY_REREAD_ATTEMPTS) {
            try {
                Thread.sleep(VERIFY_REREAD_DELAY_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            readBack = getCurrentTimeout(context)
            verified = isTimeoutVerified(requested = timeoutMs, actual = readBack)
            rereads++
        }
        Log.d(TAG, "setTimeout: requested=$timeoutMs, readBack=$readBack, putIntSuccess=$putSuccess, verified=$verified (rereads=$rereads)")

        return verified
    }

    /**
     * Whether an unverified write should be re-verified once because the latest read-back
     * already holds the requested value (async-provider stale-read race, not a rejection).
     *
     * The re-verify itself performs a real put + verify, so a flipped flag always reflects a
     * genuinely confirmed write — never blind trust of the read-back. Restore bookkeeping
     * stays coherent either way: it was already decided from the pre-write read, so a
     * pre-existing extended default keeps KEY_SETTING_CHANGED=false (deactivate leaves it
     * untouched) while a landed write keeps the saved original (deactivate restores it).
     */
    fun shouldReverifyWrite(success: Boolean, readBack: Int, requested: Int): Boolean {
        return !success && isTimeoutVerified(requested, readBack)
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

    /**
     * Checks if the timeout is extended (either 30m or 10m clamped fallback).
     */
    fun isExtendedTimeout(ms: Int): Boolean {
        return is30mActive(ms) || (ms in 590_000..610_000)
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
     * Activates 30-minute stay awake mode:
     * 1. Confirms WRITE_SETTINGS permission and Battery Saver is inactive.
     * 2. Captures current timeout as original timeout (if not already extended).
     * 3. Attempts system setting write with clamping & fallback BEFORE committing active state.
     * 4. If neither 30m nor 10m applies, aborts cleanly and returns null (preventing false positive UI).
     * 5. Sets persistent active flag, monotonic timestamp, and wall timestamp.
     * 6. Schedules AlarmManager auto-expiration for the actually-applied duration
     *    ([appliedTimeout], 30m or clamped 10m) on ELAPSED_REALTIME_WAKEUP.
     * 7. Starts [ScreenStayAwakeService] (foreground service owning the WakeLock) when
     *    [manageService] is true (user-visible entry points only; never from boot/receivers).
     *
     * @return the actually-applied timeout (30m, or clamped 10m on restrictive OEMs), or null on failure.
     */
    fun activate(context: Context, manageService: Boolean = true): Int? {
        if (!hasWriteSettingsPermission(context)) {
            Log.w(TAG, "Cannot activate: WRITE_SETTINGS permission not granted")
            return null
        }

        if (isPowerSaveMode(context)) {
            Log.w(TAG, "Cannot activate: Battery Saver (Power Save Mode) is active")
            return null
        }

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
            // apply() to avoid main-thread jank; no immediate synchronous read required.
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SETTING_CHANGED, false)
                .apply()
        }

        // Attempt system setting write with clamping & fallback BEFORE committing active state!
        // Async-provider tolerance: setTimeout already re-reads on a stale first read-back; if
        // the fresh read still shows the target despite an unverified flag, re-verify once with
        // a real put + verify (now stable) instead of failing with a misleading toast.
        var success30m = setTimeout(context, TIMEOUT_30M)
        var readBack30m = getCurrentTimeout(context)
        if (shouldReverifyWrite(success30m, readBack30m, TIMEOUT_30M)) {
            Log.i(TAG, "30m read-back already at target ($readBack30m ms) despite unverified write; re-verifying once")
            success30m = setTimeout(context, TIMEOUT_30M)
            readBack30m = getCurrentTimeout(context)
        }

        var success10m = false
        var readBack10m = readBack30m

        if (shouldAttempt10mFallback(success30m, readBack30m)) {
            Log.w(TAG, "OEM rejected 30m ($TIMEOUT_30M, now $readBack30m); attempting 10m fallback ($TIMEOUT_10M)")
            success10m = setTimeout(context, TIMEOUT_10M)
            readBack10m = getCurrentTimeout(context)
            // Safe: pre-existing 10m defaults read back as 10m above and skip this fallback
            // entirely, so a verifying read-back in here proves OUR 10m write landed.
            if (shouldReverifyWrite(success10m, readBack10m, TIMEOUT_10M)) {
                Log.i(TAG, "10m read-back already at target ($readBack10m ms) despite unverified write; re-verifying once")
                success10m = setTimeout(context, TIMEOUT_10M)
                readBack10m = getCurrentTimeout(context)
            }
        }

        val appliedTimeout = resolveAppliedTimeout(
            success30m = success30m,
            readBack30m = readBack30m,
            success10m = success10m,
            readBack10m = readBack10m
        )

        if (appliedTimeout == null) {
            Log.e(TAG, "Activation failed: neither 30m nor 10m took effect in Settings.System (current=$readBack10m ms)")
            clearOriginalTimeout(context)
            return null
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // apply() to avoid main-thread jank; in-memory prefs are immediately consistent
        // and no same-call synchronous disk read-back requires commit().
        prefs.edit()
            .putBoolean(KEY_TILE_ACTIVE, true)
            .putLong(KEY_ACTIVATED_AT, nowElapsed)
            .putLong(KEY_ACTIVATED_AT_WALL, nowWall)
            .putInt(KEY_ACTUAL_TIMEOUT, appliedTimeout)
            .apply()

        setPersistedFailureCount(context, 0)
        lastReassertAtMs = nowElapsed

        // Schedule auto-expire alarm for the actually-applied duration so the session
        // length matches the system value (10m clamp must not linger for 30m).
        // Write-before-commit: Settings.System was already updated above; the service
        // starts after so the physical WakeLock guarantee follows the verified write.
        scheduleAutoExpireAlarm(context, appliedTimeout.toLong())

        // Start the foreground keep-awake service after the verified Settings write
        // (write-before-commit since v36); the physical guarantee follows the setting.
        if (manageService) {
            startStayAwakeService(context)
        }

        notifyTileService(context)
        return appliedTimeout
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

        if (hasWriteSettingsPermission(context)) {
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
                    if (success || isExtendedTimeout(readBack)) {
                        setPersistedFailureCount(context, 0)
                        if (isExtendedTimeout(readBack)) {
                            val verifiedApplied = if (is30mActive(readBack)) readBack else if (readBack in 590_000..610_000) readBack else applied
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
                            Log.e(TAG, "Max re-assertion attempts reached ($MAX_REASSERT_ATTEMPTS); OEM persistently reverting. Deactivating session.")
                            deactivate(context)
                            return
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
