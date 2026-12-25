package com.rudra.one.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.rudra.one.MainActivity
import com.rudra.one.R
import com.rudra.one.widget.data.CalendarHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service providing 0ms latency synchronization for the Niagara Glance widget.
 *
 * Keeps the application process in FOREGROUND_SERVICE priority, preventing ColorOS / Realme UI
 * process freezing (cgroups freezer). Maintains a sub-second coroutine ticker loop aligned with
 * the top of every minute, alongside live battery, screen-on, charger, and calendar event listeners.
 */
class NiagaraGlanceService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var foregroundStarted: Boolean = false
    private var tickerJob: Job? = null
    private var internalReceiver: BroadcastReceiver? = null
    private var calendarObserver: ContentObserver? = null
    private var lastCalendarRefreshMs: Long = 0L
    private var calendarTrailingRefresh: Runnable? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "onCreate; starting live sync")
        GlanceRenderer.preloadFonts(this)
        val pm = getSystemService(android.os.PowerManager::class.java)
        wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "one:NiagaraGlanceLiveSync")?.apply {
            setReferenceCounted(false)
        }
        startForegroundWithNotification()
        if (!foregroundStarted) {
            isRunning = false
            return
        }
        activeInstance = this
        isRunning = true
        // This service's receiver now handles battery/screen/time events; drop the
        // app-level fallback monitor so each event is processed once, not twice.
        NiagaraGlanceWidgetReceiver.releaseMonitorForService(this)
        registerInternalReceiver()
        registerCalendarObserver()
        startTicker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundStarted) {
            Log.w(TAG, "startForeground did not succeed; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        val ids = widgetIds(this)
        if (ids.isEmpty()) {
            Log.i(TAG, "No widgets; stopping")
            stopSelf()
            return START_NOT_STICKY
        }
        // Force an immediate refresh on service start
        registerCalendarObserver()
        NiagaraGlanceWidgetReceiver.pushFast(this, force = true)
        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(this)
        startTicker()
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "onDestroy; unregistering receivers, releasing WakeLock")
        isRunning = false
        if (activeInstance === this) activeInstance = null
        tickerJob?.cancel()
        serviceScope.cancel()
        unregisterInternalReceiver()
        unregisterCalendarObserver()
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                Log.d(TAG, "Glance WakeLock released")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing glance WakeLock", e)
        }
        wakeLock = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
    }

    private fun startForegroundWithNotification() {
        createNotificationChannel()

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            2001,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_glance_notif)
            .setContentTitle(getString(R.string.widget_name))
            .setContentText("Live widget synchronization active")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setShowWhen(false)
            .setContentIntent(pendingIntent)
            .build()

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                fgsType
            )
            foregroundStarted = true
        } catch (e: Exception) {
            foregroundStarted = false
            Log.w(TAG, "startForeground denied; stopping to avoid background linger", e)
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            val existing = mgr.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Glance Live Synchronization",
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = "Maintains zero-delay clock and real-time battery synchronization on the home screen widget"
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                }
                mgr.createNotificationChannel(channel)
            }
        }
    }

    private fun acquireBriefWakeLock(timeoutMs: Long) {
        try {
            wakeLock?.acquire(timeoutMs)
            Log.d(TAG, "Glance WakeLock acquired for ${timeoutMs}ms")
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire glance WakeLock", e)
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = serviceScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                // Target next minute boundary + 10ms offset to strictly land on the new minute
                val nextMinuteMs = ((now / 60_000L) + 1L) * 60_000L + 10L
                val delayMs = (nextMinuteMs - now).coerceAtLeast(10L)

                // Pre-render the upcoming minute in advance so the tick is instant
                try {
                    GlanceRenderer.preRenderNextMinute(this@NiagaraGlanceService, nextMinuteMs)
                } catch (_: Exception) {
                }

                if (GlanceCache.shouldRefreshCalendar(nextMinuteMs)) {
                    try {
                        if (CalendarHelper.hasPermission(this@NiagaraGlanceService)) {
                            val gen = GlanceCache.claimCalendarQuery()
                            val details = CalendarHelper.getNextEventDetails(this@NiagaraGlanceService, nextMinuteMs)
                            // Latest query wins (see pushFull): a dropped publish
                            // keeps fetchedAt untouched, so the next tick retries.
                            GlanceCache.publishCalendarResult(this@NiagaraGlanceService, gen, details)
                        }
                    } catch (_: Exception) {
                    }
                }

                delay(delayMs)

                // Push clock update instantly at the top of the minute
                NiagaraGlanceWidgetReceiver.pushFast(this@NiagaraGlanceService, force = true)
                NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(this@NiagaraGlanceService)
                // The ticker re-arms the minute alarm before it can fire, so it also owns
                // the periodic stale-weather refresh, only while someone can see the widget.
                val interactive = getSystemService(android.os.PowerManager::class.java)?.isInteractive == true
                if (interactive) NiagaraGlanceWidgetReceiver.refreshIfStale(this@NiagaraGlanceService)
            }
        }
    }

    private fun registerInternalReceiver() {
        if (internalReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_TIME_TICK -> {
                        acquireBriefWakeLock(1000L)
                        NiagaraGlanceWidgetReceiver.pushFast(context, force = true)
                        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(context)
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        acquireBriefWakeLock(2000L)
                        NiagaraGlanceWidgetReceiver.pushFast(context, force = true)
                        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(context)
                        // This receiver replaces the app-level monitor while the service
                        // runs, so it must also do the monitor's stale weather refresh.
                        NiagaraGlanceWidgetReceiver.refreshIfStale(context)
                        startTicker()
                    }
                    Intent.ACTION_SCREEN_OFF -> {
                        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(context)
                    }
                    Intent.ACTION_BATTERY_CHANGED -> {
                        NiagaraGlanceWidgetReceiver.pushFast(context, force = false)
                    }
                    Intent.ACTION_POWER_CONNECTED -> {
                        NiagaraGlanceWidgetReceiver.onPowerConnected(context)
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        NiagaraGlanceWidgetReceiver.onPowerDisconnected(context)
                    }
                    Intent.ACTION_TIME_CHANGED,
                    Intent.ACTION_TIMEZONE_CHANGED,
                    Intent.ACTION_DATE_CHANGED,
                    Intent.ACTION_LOCALE_CHANGED -> {
                        acquireBriefWakeLock(1000L)
                        NiagaraGlanceWidgetReceiver.pushFast(context, force = true)
                        NiagaraGlanceWidgetReceiver.scheduleMinuteAlarm(context)
                        startTicker()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
            internalReceiver = receiver
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register internal receiver", e)
        }
    }

    private fun unregisterInternalReceiver() {
        val receiver = internalReceiver ?: return
        try {
            unregisterReceiver(receiver)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister internal receiver", e)
        } finally {
            internalReceiver = null
        }
    }

    private fun ensureCalendarObserver() {
        val action = {
            if (isRunning && activeInstance === this) {
                registerCalendarObserver()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post(action)
    }

    private fun registerCalendarObserver() {
        if (calendarObserver != null) return
        if (!CalendarHelper.hasPermission(this)) {
            return
        }
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                // Calendar sync bursts fire many onChange calls: refresh on the
                // leading edge, then at most one trailing refresh per 1s window.
                // Without the trailing edge, a delete landing inside a burst was
                // silently dropped and the stale event lingered for minutes.
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - lastCalendarRefreshMs
                if (lastCalendarRefreshMs != 0L && elapsed in 0 until 1000L) {
                    if (calendarTrailingRefresh == null) {
                        val trailing = Runnable {
                            calendarTrailingRefresh = null
                            lastCalendarRefreshMs = SystemClock.elapsedRealtime()
                            NiagaraGlanceWidgetReceiver.refreshCalendar(this@NiagaraGlanceService)
                        }
                        calendarTrailingRefresh = trailing
                        mainHandler.postDelayed(trailing, 1000L - elapsed)
                    }
                    return
                }
                lastCalendarRefreshMs = now
                NiagaraGlanceWidgetReceiver.refreshCalendar(this@NiagaraGlanceService)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?, flags: Int) {
                onChange(selfChange, uri)
            }
        }
        try {
            // Query reads Instances, but edits can notify Events / Attendees /
            // Calendars / Instances independently (attendee response, recurring
            // expansion, calendar delete, sync). Observe all four.
            val uris = listOf(
                CalendarContract.Events.CONTENT_URI,
                CalendarContract.Instances.CONTENT_URI,
                CalendarContract.Calendars.CONTENT_URI,
                CalendarContract.Attendees.CONTENT_URI
            )
            for (uri in uris) {
                contentResolver.registerContentObserver(uri, true, observer)
            }
            calendarObserver = observer
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register calendar observer", e)
        }
    }

    private fun unregisterCalendarObserver() {
        val observer = calendarObserver ?: return
        try {
            contentResolver.unregisterContentObserver(observer)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to unregister calendar observer", e)
        } finally {
            calendarObserver = null
        }
        try {
            calendarTrailingRefresh?.let { mainHandler.removeCallbacks(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove calendar trailing refresh", e)
        } finally {
            calendarTrailingRefresh = null
        }
    }

    companion object {
        private const val TAG = "NiagaraGlanceSvc"
        private const val CHANNEL_ID = "niagara_glance_live_sync"
        private const val NOTIFICATION_ID = 8801

        @Volatile var isRunning: Boolean = false
        @Volatile private var activeInstance: NiagaraGlanceService? = null

        fun startIfWidgetsExist(context: Context) {
            val app = context.applicationContext
            val ids = widgetIds(app)
            if (ids.isEmpty()) {
                stop(app)
                return
            }
            if (isRunning) {
                activeInstance?.ensureCalendarObserver()
                return
            }
            val intent = Intent(app, NiagaraGlanceService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException on Android 14 when invoked from
                // background; fallback exact alarms and foreground activity launch handle it.
                Log.w(TAG, "Could not start glance service from background", e)
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, NiagaraGlanceService::class.java)
            try {
                app.stopService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop glance service", e)
            }
        }

        private fun widgetIds(context: Context): IntArray {
            val mgr = AppWidgetManager.getInstance(context)
            return mgr.getAppWidgetIds(ComponentName(context, NiagaraGlanceWidgetReceiver::class.java))
                ?: intArrayOf()
        }
    }
}
