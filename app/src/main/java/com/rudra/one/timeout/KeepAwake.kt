package com.rudra.one.timeout

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.quicksettings.TileService
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationCompat
import com.rudra.one.MainActivity
import com.rudra.one.R
import com.rudra.one.service.ScreenTimeoutTileService
import java.util.Date

/**
 * Android entry point for the 30-minute keep-awake session. Every caller (tile, app,
 * notification, alarm, boot, service) goes through here.
 *
 * The screen is held by three independent layers; any one is enough:
 *  1. Overlay window with FLAG_KEEP_SCREEN_ON (needs "Display over other apps").
 *     The system's own keep-screen-on path, the same one a video player uses. Most reliable
 *     on ColorOS, where per-app screen wake locks can be ignored.
 *  2. SCREEN_BRIGHT wake lock held by [KeepAwakeService] (no permission needed).
 *  3. Auto screen off set to 30 min (needs "Modify system settings"), always restored.
 *
 * State lives in [KeepAwakeEngine]; this object only adds the Android side effects.
 */
object KeepAwake {
    private const val TAG = "KeepAwake"
    private const val PREFS = "keep_awake_session"
    private const val REQUEST_EXPIRE = 8842
    private const val RESTORE_NOTIFICATION_ID = 8803
    private const val EXPIRY_WINDOW_MS = 10 * 60_000L

    const val ACTION_EXPIRE = "com.rudra.one.timeout.ACTION_KEEP_AWAKE_EXPIRE"

    @Volatile private var engine: KeepAwakeEngine? = null

    fun engine(context: Context): KeepAwakeEngine {
        engine?.let { return it }
        synchronized(this) {
            engine?.let { return it }
            val app = context.applicationContext
            migrateLegacyPrefs(app)
            return KeepAwakeEngine(
                settings = SystemTimeoutSettings(app),
                store = PrefsSessionStore(app),
                clock = SystemSessionClock(app),
            ).also { engine = it }
        }
    }

    fun isActive(context: Context): Boolean = engine(context).isActive()

    fun isServiceRunning(): Boolean = KeepAwakeService.isRunning

    fun remainingMs(context: Context): Long = engine(context).remainingMs()

    /** Wall-clock end of the current session (display only). */
    fun endsAtWall(context: Context): Long = System.currentTimeMillis() + remainingMs(context)

    fun formatEndTime(context: Context): String =
        DateFormat.getTimeFormat(context).format(Date(endsAtWall(context)))

    /**
     * Starts a session. Call from a user-visible context (resumed Activity, notification
     * action) so the foreground service is allowed to start.
     * @return true if the screen is actually being held: the service started, or at least
     * Auto screen off now reads 30 min. When neither holds, the session is rolled back
     * (setting restored, state cleared) so the app never claims "on" while doing nothing.
     */
    fun start(context: Context): Boolean {
        val overlay = canDrawOverlays(context)
        val result = engine(context).start(overlayActive = overlay)
        Log.i(TAG, "start: settingApplied=${result.settingApplied} overlay=$overlay")
        scheduleExpiry(context, result.remainingMs)
        val started = startService(context)
        if (!started && !result.settingApplied) {
            Log.w(TAG, "start: nothing can hold the screen; rolling back")
            stop(context)
            return false
        }
        notifyTile(context)
        updateRestoreNotice(context) // a new session supersedes any "not restored" notice
        return true
    }

    fun stop(context: Context): KeepAwakeEngine.RestoreResult {
        val result = engine(context).stop()
        Log.i(TAG, "stop: $result")
        cancelExpiry(context)
        stopService(context)
        notifyTile(context)
        updateRestoreNotice(context)
        return result
    }

    /**
     * Repairs everything from any entry point (app start, tile shown, boot, alarm, screen
     * events). Ends an expired session, retries an owed restore, and re-attaches the service
     * to a live session when the platform allows it.
     */
    fun reconcile(context: Context): KeepAwakeEngine.Reconciled {
        val result = try {
            engine(context).reconcile()
        } catch (e: Exception) {
            Log.w(TAG, "reconcile failed", e)
            return KeepAwakeEngine.Reconciled.IDLE
        }
        when (result) {
            KeepAwakeEngine.Reconciled.ENDED -> {
                Log.i(TAG, "reconcile: session expired; ended")
                cancelExpiry(context)
                stopService(context)
                notifyTile(context)
                updateRestoreNotice(context)
            }
            KeepAwakeEngine.Reconciled.ACTIVE -> {
                if (KeepAwakeService.isRunning) {
                    KeepAwakeService.refreshHolds()
                } else {
                    // Allowed when visible / overlay granted / exempt broadcast; otherwise
                    // the throw is caught and the alarm still ends the session on time.
                    startService(context)
                }
            }
            KeepAwakeEngine.Reconciled.IDLE -> updateRestoreNotice(context)
        }
        return result
    }

    /**
     * If the session is over but Auto screen off could not be put back (e.g. the OEM
     * rejected a write from a background context), say so with a notification that opens
     * One: MainActivity.onResume retries from a resumed Activity, the context every OEM
     * honours. Cleared as soon as nothing is owed. Silent no-op without notification
     * permission.
     */
    private fun updateRestoreNotice(context: Context) {
        try {
            val app = context.applicationContext
            val mgr = app.getSystemService(NotificationManager::class.java) ?: return
            val engine = engine(app)
            val original = engine.originalTimeout()
            if (engine.isActive() || !engine.restoreOwed() || original == null) {
                mgr.cancel(RESTORE_NOTIFICATION_ID)
                return
            }
            KeepAwakeService.ensureChannel(app)
            val open = PendingIntent.getActivity(
                app,
                3003,
                Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = NotificationCompat.Builder(app, KeepAwakeService.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_screen_timeout)
                .setContentTitle(app.getString(R.string.keep_awake_restore_notif_title))
                .setContentText(app.getString(R.string.keep_awake_restore_notif_text, formatTimeoutVerbose(original)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()
            mgr.notify(RESTORE_NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            // SecurityException without POST_NOTIFICATIONS: the in-app card still shows it.
            Log.w(TAG, "Restore notice not shown (${e.javaClass.simpleName})")
        }
    }

    fun onSettingChanged(context: Context) {
        try {
            if (engine(context).onSettingChanged(overlayActive = canDrawOverlays(context))) {
                Log.i(TAG, "Auto screen off reverted; re-applied 30 min")
            }
        } catch (e: Exception) {
            Log.w(TAG, "onSettingChanged failed", e)
        }
    }

    // ---- Permissions ----

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun canWriteSettings(context: Context): Boolean = Settings.System.canWrite(context)

    fun canScheduleExactAlarms(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    fun resetTimeoutToDefault(context: Context, timeoutMs: Int = 30_000): Boolean {
        val app = context.applicationContext
        if (!canWriteSettings(app)) return false
        val eng = engine(app)
        val ok = synchronized(eng) {
            if (eng.isActive()) return@synchronized false
            SystemTimeoutSettings(app).write(timeoutMs)
            val matched = systemTimeout(app) == timeoutMs
            if (matched && eng.restoreOwed()) {
                val store = PrefsSessionStore(app)
                store.save(store.load().copy(restoreOwed = false, originalTimeout = 0))
            }
            matched
        }
        if (ok) {
            notifyTile(app)
            updateRestoreNotice(app)
        }
        return ok
    }

    fun openOverlaySettings(context: Context): Boolean = openFirst(
        context,
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
    )

    fun openWriteSettings(context: Context): Boolean = openFirst(
        context,
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")),
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS),
    )

    private fun openFirst(context: Context, vararg intents: Intent): Boolean {
        for (intent in intents.toList() + Intent(Settings.ACTION_SETTINGS)) {
            try {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Exception) {
            }
        }
        return false
    }

    /** Current Auto screen off in ms, or null if unreadable. */
    fun systemTimeout(context: Context): Int? = SystemTimeoutSettings(context.applicationContext).read()

    // ---- Formatting ----

    fun formatTimeout(ms: Int): String = when {
        ms <= 0 || ms >= 86_400_000 -> "Never"
        ms < 60_000 -> "${ms / 1_000}s"
        ms % 60_000 == 0 -> "${ms / 60_000}m"
        else -> "${ms / 60_000}m ${(ms % 60_000) / 1_000}s"
    }

    fun formatTimeoutVerbose(ms: Int): String = when {
        ms <= 0 || ms >= 86_400_000 -> "never"
        ms < 60_000 -> plural(ms / 1_000, "second")
        ms % 60_000 == 0 -> plural(ms / 60_000, "minute")
        else -> "${plural(ms / 60_000, "min")} ${plural((ms % 60_000) / 1_000, "sec")}"
    }

    private fun plural(n: Int, unit: String) = if (n == 1) "1 $unit" else "$n ${unit}s"

    // ---- Side effects ----

    private fun startService(context: Context): Boolean {
        val app = context.applicationContext
        return try {
            app.startForegroundService(
                Intent(app, KeepAwakeService::class.java).setAction(KeepAwakeService.ACTION_START)
            )
            true
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException from a background context.
            Log.w(TAG, "Keep-awake service not started (${e.javaClass.simpleName})")
            false
        }
    }

    private fun stopService(context: Context) {
        try {
            val app = context.applicationContext
            app.stopService(Intent(app, KeepAwakeService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "stopService failed", e)
        }
    }

    fun notifyTile(context: Context) {
        try {
            TileService.requestListeningState(context, ComponentName(context, ScreenTimeoutTileService::class.java))
        } catch (_: Exception) {
        }
    }

    private fun expiryIntent(context: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context,
        REQUEST_EXPIRE,
        Intent(context, KeepAwakeReceiver::class.java).setAction(ACTION_EXPIRE),
        flags or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Backup end trigger for when the service is dead or asleep. The service timer is primary. */
    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleExpiry(context: Context, delayMs: Long) {
        try {
            val am = context.getSystemService(AlarmManager::class.java) ?: return
            val pi = expiryIntent(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
            val at = SystemClock.elapsedRealtime() + delayMs + 1_000L
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
            if (exact) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            } else {
                // Without exact-alarm access, setAndAllowWhileIdle may fire ~0.75 x 30 min
                // late. A 10-minute window (the minimum allowed) caps the lateness.
                am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, EXPIRY_WINDOW_MS, pi)
            }
        } catch (e: Exception) {
            Log.w(TAG, "scheduleExpiry failed", e)
        }
    }

    private fun cancelExpiry(context: Context) {
        try {
            val pi = expiryIntent(context, PendingIntent.FLAG_NO_CREATE) ?: return
            context.getSystemService(AlarmManager::class.java)?.cancel(pi)
            pi.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "cancelExpiry failed", e)
        }
    }

    /**
     * Carries an owed restore over from the pre-rework implementation (prefs
     * "screen_timeout_prefs"), so an update mid-session cannot strand Auto screen off at
     * 30 min. Any old session ends; the next reconcile restores the original value.
     */
    private fun migrateLegacyPrefs(app: Context) {
        try {
            val old = app.getSharedPreferences("screen_timeout_prefs", Context.MODE_PRIVATE)
            if (old.all.isEmpty()) return
            val changed = old.getBoolean("tile_changed_setting", false)
            val original = old.getInt("original_screen_timeout", -1)
            if (changed && original > 0) {
                PrefsSessionStore(app).save(
                    KeepAwakeEngine.SessionState(restoreOwed = true, originalTimeout = original)
                )
            }
            old.edit().clear().commit()
        } catch (e: Exception) {
            Log.w(TAG, "Legacy prefs migration failed", e)
        }
    }

    // ---- Engine adapters ----

    private class SystemTimeoutSettings(private val context: Context) : KeepAwakeEngine.TimeoutSettings {
        override fun canWrite(): Boolean = try {
            Settings.System.canWrite(context)
        } catch (_: Exception) {
            false
        }

        override fun read(): Int? = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        } catch (_: Exception) {
            null
        }

        override fun write(timeoutMs: Int): Boolean = try {
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, timeoutMs)
        } catch (e: Exception) {
            Log.w(TAG, "SCREEN_OFF_TIMEOUT write rejected: ${e.javaClass.simpleName}")
            false
        }
    }

    private class PrefsSessionStore(context: Context) : KeepAwakeEngine.SessionStore {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        override fun load() = KeepAwakeEngine.SessionState(
            active = prefs.getBoolean("active", false),
            endsAtElapsed = prefs.getLong("ends_at_elapsed", 0L),
            bootCount = prefs.getInt("boot_count", -1),
            restoreOwed = prefs.getBoolean("restore_owed", false),
            originalTimeout = prefs.getInt("original_timeout", 0),
            reasserts = prefs.getInt("reasserts", 0),
            lastReassertElapsed = prefs.getLong("last_reassert_elapsed", 0L),
        )

        override fun save(state: KeepAwakeEngine.SessionState) {
            // commit(): the original value must be on disk before Settings is touched.
            prefs.edit()
                .putBoolean("active", state.active)
                .putLong("ends_at_elapsed", state.endsAtElapsed)
                .putInt("boot_count", state.bootCount)
                .putBoolean("restore_owed", state.restoreOwed)
                .putInt("original_timeout", state.originalTimeout)
                .putInt("reasserts", state.reasserts)
                .putLong("last_reassert_elapsed", state.lastReassertElapsed)
                .commit()
        }
    }

    private class SystemSessionClock(private val context: Context) : KeepAwakeEngine.SessionClock {
        override fun elapsed(): Long = SystemClock.elapsedRealtime()
        override fun bootCount(): Int = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) {
            -1
        }
    }
}
