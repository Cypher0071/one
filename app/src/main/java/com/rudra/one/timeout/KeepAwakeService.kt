package com.rudra.one.timeout

import android.app.KeyguardManager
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
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rudra.one.MainActivity
import com.rudra.one.R
import java.lang.ref.WeakReference

/**
 * Foreground service that physically holds the screen on for the active session.
 *
 * Holds (each one alone keeps the screen on):
 *  - a 1x1 invisible overlay window with FLAG_KEEP_SCREEN_ON, if "Display over other apps"
 *    is granted. The window manager hides it under the lock screen, so a pocketed phone
 *    is not kept awake there.
 *  - a SCREEN_BRIGHT wake lock, held only while the screen is on and unlocked.
 *
 * Rules that keep this crash-free on Android 12+:
 *  - startForeground() is the first thing onStartCommand does, on every path. Stopping a
 *    service started with startForegroundService() before that call crashes the app.
 *  - The service never decides session state itself; it asks [KeepAwake].
 */
class KeepAwakeService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var overlay: View? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var timeoutObserver: ContentObserver? = null

    private val endCheck = Runnable { checkSession() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        registerScreenReceiver()
        registerTimeoutObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always first; see class doc.
        val foreground = goForeground()

        if (intent?.action == ACTION_STOP) {
            isRunning = false
            activeInstance = null
            KeepAwake.stop(this) // stops this service
            return START_NOT_STICKY
        }
        if (!foreground) {
            // Roll back active=false and restore SCREEN_OFF_TIMEOUT so the app never claims
            // "Active" with zero holds.
            isRunning = false
            activeInstance = null
            KeepAwake.stop(this)
            stopSelf()
            return START_NOT_STICKY
        }
        // Mark running before reconcile() so Reconciled.ACTIVE calls refreshHolds()
        // instead of re-entering startForegroundService() in a loop.
        activeInstance = WeakReference(this)
        isRunning = true
        if (KeepAwake.reconcile(this) != KeepAwakeEngine.Reconciled.ACTIVE) {
            isRunning = false
            activeInstance = null
            stopSelf()
            return START_NOT_STICKY
        }
        applyHolds()
        scheduleEndCheck()
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        activeInstance = null
        handler.removeCallbacksAndMessages(null)
        unregisterScreenReceiver()
        unregisterTimeoutObserver()
        releaseWakeLock()
        removeOverlay()
        super.onDestroy()
    }

    private fun checkSession() {
        if (KeepAwake.reconcile(this) != KeepAwakeEngine.Reconciled.ACTIVE) {
            stopSelf()
            return
        }
        // Backup in case ColorOS reverted SCREEN_OFF_TIMEOUT without firing ContentObserver.
        if (!KeepAwake.canDrawOverlays(this)) KeepAwake.onSettingChanged(this)
        applyHolds()
        scheduleEndCheck()
    }

    private fun scheduleEndCheck() {
        handler.removeCallbacks(endCheck)
        val remaining = KeepAwake.remainingMs(this)
        // Re-check at least every minute so a skewed Handler (deep sleep) cannot overrun.
        handler.postDelayed(endCheck, (remaining + 250L).coerceIn(250L, 60_000L))
    }

    // ---- Holds ----

    private fun applyHolds() {
        val pm = getSystemService(PowerManager::class.java)
        val km = getSystemService(KeyguardManager::class.java)
        val usable = pm?.isInteractive == true && km?.isKeyguardLocked != true

        if (KeepAwake.canDrawOverlays(this)) addOverlay() else removeOverlay()
        if (usable) acquireWakeLock(pm) else releaseWakeLock()
    }

    private fun addOverlay() {
        if (overlay != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "OneKeepAwake"
        }
        val view = View(this)
        try {
            wm.addView(view, params)
            overlay = view
            Log.i(TAG, "Overlay keep-screen-on window added")
        } catch (e: Exception) {
            Log.w(TAG, "Overlay not added (${e.javaClass.simpleName})")
        }
    }

    private fun removeOverlay() {
        val view = overlay ?: return
        overlay = null
        try {
            getSystemService(WindowManager::class.java)?.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWakeLock(pm: PowerManager?) {
        val remaining = KeepAwake.remainingMs(this)
        if (pm == null || remaining <= 0L) return
        try {
            val lock = wakeLock ?: pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "One:KeepAwake")
                .apply { setReferenceCounted(false) }
                .also { wakeLock = it }
            // Re-acquire with the exact remaining time so the lock can never outlive the session.
            lock.acquire(remaining)
        } catch (e: Exception) {
            Log.w(TAG, "Wake lock not acquired", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
    }

    // ---- Listeners ----

    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> releaseWakeLock()
                    else -> checkSession() // SCREEN_ON / USER_PRESENT
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "Screen receiver not registered", e)
        }
    }

    private fun unregisterScreenReceiver() {
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
    }

    private fun registerTimeoutObserver() {
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) = KeepAwake.onSettingChanged(this@KeepAwakeService)
        }
        try {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_OFF_TIMEOUT),
                false,
                observer,
            )
            timeoutObserver = observer
        } catch (e: Exception) {
            Log.w(TAG, "Timeout observer not registered", e)
        }
    }

    private fun unregisterTimeoutObserver() {
        timeoutObserver?.let { runCatching { contentResolver.unregisterContentObserver(it) } }
        timeoutObserver = null
    }

    // ---- Notification ----

    private fun goForeground(): Boolean {
        val remaining = KeepAwake.remainingMs(this)
        val openApp = PendingIntent.getActivity(
            this,
            3001,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val turnOff = PendingIntent.getBroadcast(
            this,
            3002,
            Intent(this, KeepAwakeStopReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_screen_timeout)
            .setContentTitle(getString(R.string.stay_awake_notif_title))
            .setContentText(getString(R.string.stay_awake_notif_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openApp)
            .addAction(R.drawable.ic_screen_timeout, getString(R.string.stay_awake_notif_action), turnOff)
        if (remaining > 0L) {
            // Live countdown rendered by the system; no ticking needed.
            builder.setWhen(System.currentTimeMillis() + remaining)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, builder.build(), type)
            true
        } catch (e: Exception) {
            Log.w(TAG, "startForeground denied", e)
            false
        }
    }

    private fun createChannel() = ensureChannel(this)

    companion object {
        private const val TAG = "KeepAwakeService"
        const val ACTION_START = "com.rudra.one.timeout.ACTION_KEEP_AWAKE_START"
        const val ACTION_STOP = "com.rudra.one.timeout.ACTION_KEEP_AWAKE_STOP"
        const val CHANNEL_ID = "screen_stay_awake"
        private const val NOTIFICATION_ID = 8802

        @Volatile var isRunning: Boolean = false
            private set

        @Volatile private var activeInstance: WeakReference<KeepAwakeService>? = null

        fun refreshHolds() {
            activeInstance?.get()?.let { svc ->
                svc.handler.post {
                    if (isRunning && activeInstance?.get() === svc) svc.applyHolds()
                }
            }
        }

        fun ensureChannel(context: Context) {
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.stay_awake_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = context.getString(R.string.stay_awake_channel_desc)
                    setShowBadge(false)
                    enableVibration(false)
                    setSound(null, null)
                }
            )
        }
    }
}
