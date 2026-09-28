package com.rudra.one.timeout

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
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
 * Uses SCREEN_DIM_WAKE_LOCK (allows natural dimming without burning 100% full brightness)
 * without ON_AFTER_RELEASE (which would wake the screen on release in pockets).
 * Dynamically releases the WakeLock on SCREEN_OFF and re-acquires on SCREEN_ON to prevent
 * ColorOS/OEM background killers from killing the service for screen wake lock leaks.
 *
 * Started ONLY from user-visible entry points (tile tap after unlock, in-app button,
 * notification action). Never from boot receivers or app cold start: Android 12+
 * throws ForegroundServiceStartNotAllowedException for background starts.
 */
class ScreenStayAwakeService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenStateReceiver: BroadcastReceiver? = null
    private var timeoutObserver: ContentObserver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createChannel()
        // Deferred: startForeground happens in onStartCommand after session validation
        // to avoid a transient "active" flap when the session already expired (remaining==0).
        registerScreenStateReceiver()
        registerTimeoutObserver()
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
                // Validation happens BEFORE any startForeground to avoid a transient
                // "active" flap when the session already expired (remaining==0).
                if (!ScreenTimeoutHelper.isTileActive(this) || ScreenTimeoutHelper.isPowerSaveMode(this)) {
                    Log.i(TAG, "No active session or Battery Saver on; stopping without startForeground")
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (ScreenTimeoutHelper.getRemainingTimeMs(this) <= 0) {
                    Log.i(TAG, "Session expired (remaining==0); stopping without startForeground")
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
        Log.i(TAG, "onDestroy; unregistering receivers, releasing WakeLock")
        unregisterScreenStateReceiver()
        unregisterTimeoutObserver()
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
            if (!ScreenTimeoutHelper.isTileActive(this)) {
                stopSelf()
                return
            }
            if (ScreenTimeoutHelper.isPowerSaveMode(this)) {
                Log.i(TAG, "Battery Saver is active; deactivating stay-awake session and stopping service")
                ScreenTimeoutHelper.deactivate(this)
                stopSelf()
                return
            }
            val remaining = ScreenTimeoutHelper.getRemainingTimeMs(this)
            if (remaining <= 0) {
                Log.i(TAG, "No remaining session time; stopping without acquiring WakeLock")
                stopSelf()
                return
            }
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return

            val isInteractive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
                pm.isInteractive
            } else {
                @Suppress("DEPRECATION")
                pm.isScreenOn
            }
            if (!isInteractive) {
                Log.d(TAG, "Screen is currently off; deferring stay-awake WakeLock acquisition until screen turns on")
                return
            }

            @Suppress("DEPRECATION")
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_DIM_WAKE_LOCK,
                "One:ScreenStayAwake"
            )
            lock.setReferenceCounted(false)
            lock.acquire(remaining)
            wakeLock = lock
            Log.d(TAG, "Stay-awake WakeLock acquired for ${remaining}ms (SCREEN_DIM_WAKE_LOCK)")
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire stay-awake WakeLock", e)
        }
    }

    @Synchronized
    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) { it.release(); Log.d(TAG, "Stay-awake WakeLock released") } }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing stay-awake WakeLock", e)
        } finally {
            wakeLock = null
        }
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                when (intent?.action) {
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                        if (ScreenTimeoutHelper.isPowerSaveMode(context)) {
                            Log.i(TAG, "Battery Saver turned on; deactivating stay-awake session and stopping service")
                            ScreenTimeoutHelper.deactivate(this@ScreenStayAwakeService)
                            stopSelf()
                        }
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        Log.d(TAG, "Screen turned off; releasing wake lock to save battery and avoid OEM kill")
                        releaseWakeLock()
                    }
                    Intent.ACTION_SCREEN_ON,
                    Intent.ACTION_USER_PRESENT -> {
                        if (!ScreenTimeoutHelper.isTileActive(this@ScreenStayAwakeService) ||
                            ScreenTimeoutHelper.isPowerSaveMode(this@ScreenStayAwakeService)
                        ) {
                            if (ScreenTimeoutHelper.isPowerSaveMode(this@ScreenStayAwakeService)) {
                                ScreenTimeoutHelper.deactivate(this@ScreenStayAwakeService)
                            }
                            stopSelf()
                        } else {
                            Log.d(TAG, "Screen turned on; reacquiring wake lock for remaining session")
                            acquireWakeLockForRemaining()
                            startForegroundWithNotification()
                        }
                    }
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenStateReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screen state receiver", e)
        }
    }

    private fun unregisterScreenStateReceiver() {
        screenStateReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister screen state receiver", e)
            }
            screenStateReceiver = null
        }
    }

    private fun registerTimeoutObserver() {
        if (timeoutObserver != null) return
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (ScreenTimeoutHelper.isTileActive(this@ScreenStayAwakeService)) {
                    ScreenTimeoutHelper.ensureActiveSession(
                        this@ScreenStayAwakeService,
                        allowServiceStart = false
                    )
                } else {
                    stopSelf()
                }
            }
        }
        try {
            val uri = Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT) ?: return
            contentResolver.registerContentObserver(uri, false, observer)
            timeoutObserver = observer
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register ContentObserver for SCREEN_OFF_TIMEOUT", e)
        }
    }

    private fun unregisterTimeoutObserver() {
        timeoutObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister ContentObserver", e)
            }
            timeoutObserver = null
        }
    }

    private fun startForegroundWithNotification() {
        val remaining = ScreenTimeoutHelper.getRemainingTimeMs(this)
        val remainingText = if (remaining > 0) {
            val mins = ((remaining + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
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
            Log.w(TAG, "startForeground denied; stopping to avoid background linger", e)
            stopSelf()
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
