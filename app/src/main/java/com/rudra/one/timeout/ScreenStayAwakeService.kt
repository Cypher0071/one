package com.rudra.one.timeout

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rudra.one.MainActivity
import com.rudra.one.R

/**
 * Foreground service that owns the keep-awake WakeLock for an active 30m session.
 *
 * Why this exists: a Quick Settings TileService is bound by SystemUI and its process
 * becomes killable as soon as the QS panel closes (worse on Android 15+ cached-process
 * freezing). A WakeLock held there is released on process death, so the "hardware
 * guarantee" must live in a foreground service with an ongoing notification instead.
 *
 * Started ONLY from user-visible entry points (tile tap after unlock, in-app button,
 * notification action). Never from boot receivers or app cold start: Android 12+
 * throws ForegroundServiceStartNotAllowedException for background starts.
 */
class ScreenStayAwakeService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Log.i(TAG, "Stop action received; deactivating session")
                ScreenTimeoutHelper.deactivate(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                // Null intent = system restart: only resume if the session is still valid.
                if (!ScreenTimeoutHelper.isTileActive(this)) {
                    Log.i(TAG, "No active session; stopping")
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundWithNotification()
                acquireWakeLockForRemaining()
                return START_STICKY
            }
            else -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        releaseWakeLock()
        isRunning = false
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun acquireWakeLockForRemaining() {
        try {
            releaseWakeLock()
            val remaining = ScreenTimeoutHelper.getRemainingTimeMs(this).coerceAtLeast(60_000L)
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                "One:ScreenStayAwake"
            )
            lock.setReferenceCounted(false)
            lock.acquire(remaining)
            wakeLock = lock
            Log.d(TAG, "Stay-awake WakeLock acquired for ${remaining}ms")
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire stay-awake WakeLock", e)
        }
    }

    @Synchronized
    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing stay-awake WakeLock", e)
        } finally {
            wakeLock = null
        }
    }

    private fun startForegroundWithNotification() {
        val remaining = ScreenTimeoutHelper.getRemainingTimeMs(this)
        val remainingText = if (remaining > 0) {
            val mins = (remaining / 60_000L).toInt().coerceAtLeast(1)
            "$mins min left"
        } else {
            "active"
        }

        val openApp = PendingIntent.getActivity(
            this,
            3001,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val turnOff = PendingIntent.getService(
            this,
            3002,
            Intent(this, ScreenStayAwakeService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_screen_timeout)
            .setContentTitle(getString(R.string.stay_awake_notif_title))
            .setContentText(getString(R.string.stay_awake_notif_text, remainingText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setShowWhen(false)
            .setContentIntent(openApp)
            .addAction(
                R.drawable.ic_screen_timeout,
                getString(R.string.stay_awake_notif_action),
                turnOff
            )
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed", e)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.stay_awake_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = getString(R.string.stay_awake_channel_desc)
                        setShowBadge(false)
                        enableLights(false)
                        enableVibration(false)
                    }
                )
            }
        }
    }

    companion object {
        private const val TAG = "ScreenStayAwakeSvc"
        const val ACTION_START = "com.rudra.one.timeout.ACTION_STAY_AWAKE_START"
        const val ACTION_STOP = "com.rudra.one.timeout.ACTION_STAY_AWAKE_STOP"

        private const val CHANNEL_ID = "screen_stay_awake"
        private const val NOTIFICATION_ID = 8802

        @Volatile var isRunning: Boolean = false
            private set

        /** Rebuild the notification (e.g. refreshed remaining time) if the service is up. */
        fun refresh(context: Context) {
            if (!isRunning) return
            try {
                val app = context.applicationContext
                val intent = Intent(app, ScreenStayAwakeService::class.java).apply {
                    action = ACTION_START
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Could not refresh stay-awake service", e)
            }
        }
    }
}
