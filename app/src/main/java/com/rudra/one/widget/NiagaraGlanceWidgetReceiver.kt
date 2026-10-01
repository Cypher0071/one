package com.rudra.one.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NiagaraGlanceWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        pushFast(context, force = true)
        scheduleBindRetries(context)
        pushFull(context)
        scheduleMinuteAlarm(context)
        NiagaraGlanceService.startIfWidgetsExist(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        // Niagara often binds via options-changed on first drop, *before* onUpdate.
        pushFast(context, force = true)
        pushFull(context)
        scheduleMinuteAlarm(context)
        NiagaraGlanceService.startIfWidgetsExist(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        val info = BatteryHelper.getBatteryInfo(context.applicationContext)
        lastBatteryPct = info.percentage
        lastBatteryCharging = info.isCharging
        pushFast(context, force = true)
        pushFull(context)
        scheduleMinuteAlarm(context)
        NiagaraGlanceService.startIfWidgetsExist(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        unregisterBatteryMonitor(context)
        cancelMinuteAlarm(context)
        NiagaraGlanceService.stop(context)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        pushFast(context, force = true)
        pushFull(context)
        scheduleMinuteAlarm(context)
        NiagaraGlanceService.startIfWidgetsExist(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        when (action) {
            Intent.ACTION_POWER_CONNECTED -> {
                onPowerConnected(context)
            }
            Intent.ACTION_POWER_DISCONNECTED -> {
                onPowerDisconnected(context)
            }
            ACTION_FORCE_UPDATE -> {
                val pendingResult = goAsync()
                ioScope.launch {
                    try {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        val wl = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "one:MinuteAlarmWakeLock")
                        try {
                            wl?.acquire(2000L)
                            scheduleMinuteAlarm(context)
                            pushFast(context, force = true)
                            NiagaraGlanceService.startIfWidgetsExist(context)
                            if (!GlanceCache.weatherFresh() || GlanceCache.shouldRefreshCalendar(System.currentTimeMillis())) {
                                pushFull(context)
                            }
                        } finally {
                            try {
                                if (wl?.isHeld == true) wl.release()
                            } catch (_: Exception) {
                            }
                        }
                    } finally {
                        try {
                            pendingResult.finish()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            Intent.ACTION_PROVIDER_CHANGED,
            Intent.ACTION_USER_PRESENT,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                scheduleMinuteAlarm(context)
                pushFast(context, force = true)
                NiagaraGlanceService.startIfWidgetsExist(context)
                val pendingResult = goAsync()
                pushFull(context, pendingResult)
            }
        }
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_FORCE_UPDATE = "com.rudra.one.widget.ACTION_FORCE_UPDATE"
        private const val TAG = "NiagaraGlanceReceiver"

        private const val SCREEN_ON_DEBOUNCE_MS = 10_000L
        private const val MINUTE_ALARM_REQUEST = 4401

        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mainHandler = Handler(Looper.getMainLooper())

        @Volatile private var lastSnapshot: GlanceSnapshot? = null
        @Volatile private var lastBatteryPct: Int = Int.MIN_VALUE
        @Volatile private var lastBatteryCharging: Boolean? = null
        @Volatile private var lastScreenOnRefreshMs: Long = 0L
        @Volatile private var chargingOverride: Boolean? = null
        @Volatile private var batteryMonitor: BroadcastReceiver? = null
        @Volatile private var retryGeneration: Int = 0
        @Volatile private var fullJob: Job? = null

        fun ensureMonitor(context: Context) = ensureBatteryMonitorRegistered(context)

        /**
         * Paints clock/date/battery/bolt/cached weather/agenda on the calling thread.
         * Never hits the network. This is what makes plug/unplug and 1% steps match Niagara.
         */
        @JvmStatic
        fun pushFast(context: Context, force: Boolean = false) {
            val app = context.applicationContext
            ensureBatteryMonitorRegistered(app)
            val ids = widgetIds(app)
            if (ids.isEmpty()) return
            val snap = currentSnapshot(app)
            if (!force && snap == lastSnapshot) return
            lastSnapshot = snap
            val mgr = AppWidgetManager.getInstance(app)
            for (id in ids) {
                try {
                    val options = mgr.getAppWidgetOptions(id)
                    val effectiveH = getEffectiveWidgetHeightDp(options)
                    val effectiveW = getEffectiveWidgetWidthDp(options)
                    val views = GlanceRenderer.build(app, snap, effectiveH, effectiveW)
                    mgr.updateAppWidget(id, views)
                } catch (e: Exception) {
                    Log.w(TAG, "updateAppWidget failed for id=$id", e)
                }
            }
        }

        fun getEffectiveWidgetHeightDp(options: Bundle?): Int {
            if (options == null) return 0
            val h = portraitCellSize(options)?.height?.toInt() ?: 0
            if (h > 0) return h
            val minH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            return GlanceRenderer.resolveEffectiveHeight(minH, maxH)
        }

        fun getEffectiveWidgetWidthDp(options: Bundle?): Int {
            if (options == null) return 0
            val w = GlanceRenderer.pickLargestPortraitWidthDp(hostSizeWidths(options))
            if (w > 0) return w
            val minW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val maxW = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            return GlanceRenderer.resolveEffectiveWidth(minW, maxW)
        }

        /** Narrowest reported size = portrait cell (height path). */
        private fun portraitCellSize(options: Bundle?): android.util.SizeF? {
            val sizes = hostSizes(options) ?: return null
            return sizes.minByOrNull { it.width } ?: sizes.firstOrNull()
        }

        private fun hostSizeWidths(options: Bundle?): List<Float> {
            return hostSizes(options)?.map { it.width } ?: emptyList()
        }

        private fun hostSizes(options: Bundle?): List<android.util.SizeF>? {
            val opts = options ?: return null
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            return try {
                val sizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    opts.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, android.util.SizeF::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    opts.getParcelableArrayList<android.util.SizeF>(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                }
                if (sizes.isNullOrEmpty()) null else sizes
            } catch (_: Exception) {
                null
            }
        }

        @Suppress("UNUSED_PARAMETER")
        fun updateAllWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(context),
            appWidgetIds: IntArray? = null
        ) {
            pushFast(context, force = true)
            pushFull(context)
        }

        private fun currentSnapshot(context: Context): GlanceSnapshot {
            val battery = BatteryHelper.getBatteryInfo(context)
            val charging = chargingOverride ?: battery.isCharging
            lastBatteryPct = battery.percentage
            lastBatteryCharging = charging
            if (chargingOverride != null && battery.isCharging == chargingOverride) {
                chargingOverride = null
            }
            return GlanceRenderer.snapshot(
                context = context,
                batteryPct = battery.percentage,
                isCharging = charging,
                weather = GlanceCache.weather(context),
                agenda = GlanceCache.agenda(context)
            )
        }

        private fun pushFull(context: Context, pendingResult: BroadcastReceiver.PendingResult? = null) {
            val app = context.applicationContext
            ensureBatteryMonitorRegistered(app)
            fullJob?.cancel()
            fullJob = ioScope.launch {
                try {
                    if (!GlanceCache.weatherFresh()) {
                        GlanceCache.putWeather(app, WeatherHelper.fetchWeather(app))
                    }
                    // Do NOT overwrite the cached event when permission is denied:
                    // getNextEventDetails() returns null in that case, which would
                    // wipe the last-known event and extend the empty-cache TTL.
                    if (CalendarHelper.hasPermission(app)) {
                        val gen = GlanceCache.claimCalendarQuery()
                        val details = CalendarHelper.getNextEventDetails(app)
                        // Latest query wins: an older overlapping query must not
                        // overwrite newer results (e.g. resurrect a deleted event).
                        GlanceCache.publishCalendarResult(app, gen, details)
                    }
                    mainHandler.post { pushFast(app, force = true) }
                } catch (e: Exception) {
                    Log.w(TAG, "pushFull failed", e)
                    mainHandler.post { pushFast(app, force = true) }
                } finally {
                    try {
                        pendingResult?.finish()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        fun refreshCalendar(context: Context) {
            val app = context.applicationContext
            if (!CalendarHelper.hasPermission(app)) return
            ioScope.launch {
                try {
                    val gen = GlanceCache.claimCalendarQuery()
                    val details = CalendarHelper.getNextEventDetails(app)
                    // Latest query wins (see pushFull): dropped publishes keep
                    // fetchedAt untouched, so the next trigger retries.
                    GlanceCache.publishCalendarResult(app, gen, details)
                    mainHandler.post { pushFast(app, force = true) }
                } catch (e: Exception) {
                    Log.w(TAG, "refreshCalendar failed", e)
                }
            }
        }

        private fun scheduleBindRetries(context: Context) {
            val app = context.applicationContext
            val token = ++retryGeneration
            for (delay in longArrayOf(250L, 1_000L, 3_000L)) {
                mainHandler.postDelayed({
                    if (token == retryGeneration) pushFast(app, force = true)
                }, delay)
            }
        }

        fun onPowerConnected(context: Context) {
            chargingOverride = true
            pushFast(context, force = true)
            pushFull(context)
        }

        fun onPowerDisconnected(context: Context) {
            chargingOverride = false
            pushFast(context, force = true)
            pushFull(context)
        }

        fun scheduleMinuteAlarm(context: Context) {
            val app = context.applicationContext
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val ids = widgetIds(app)
            if (ids.isEmpty()) {
                cancelMinuteAlarm(app)
                return
            }
            val now = System.currentTimeMillis()
            // +10ms offset guarantees crossing into the new minute with sub-second accuracy
            val next = ((now / 60_000L) + 1L) * 60_000L + 10L
            val pi = minutePendingIntent(app)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, next, pi)
                }
            } catch (_: SecurityException) {
                try {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                } catch (_: Exception) {
                }
            } catch (_: Exception) {
            }
        }

        private fun cancelMinuteAlarm(context: Context) {
            val am = context.applicationContext.getSystemService(AlarmManager::class.java) ?: return
            am.cancel(minutePendingIntent(context.applicationContext))
        }

        private fun minutePendingIntent(app: Context): PendingIntent {
            val intent = Intent(app, NiagaraGlanceWidgetReceiver::class.java).apply {
                this.action = ACTION_FORCE_UPDATE
            }
            return PendingIntent.getBroadcast(
                app,
                MINUTE_ALARM_REQUEST,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun widgetIds(context: Context): IntArray {
            val mgr = AppWidgetManager.getInstance(context)
            return mgr.getAppWidgetIds(ComponentName(context, NiagaraGlanceWidgetReceiver::class.java))
                ?: intArrayOf()
        }

        /**
         * ACTION_BATTERY_CHANGED / ACTION_SCREEN_ON / TIME_TICK are not delivered to
         * manifest receivers. A runtime receiver on the application context covers
         * them for as long as the process is alive; POWER_* manifest actions re-arm it.
         */
        @Synchronized
        fun ensureBatteryMonitorRegistered(context: Context) {
            if (batteryMonitor != null || NiagaraGlanceService.isRunning) return
            val appContext = context.applicationContext
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    onBatteryMonitorEvent(appContext, intent)
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_TIME_TICK)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    appContext.registerReceiver(receiver, filter)
                }
                batteryMonitor = receiver
            } catch (_: Exception) {
            }
        }

        private fun onBatteryMonitorEvent(appContext: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val info = BatteryHelper.parseBatteryIntent(intent)
                    val charging = chargingOverride ?: info.isCharging
                    if (info.percentage != lastBatteryPct || charging != lastBatteryCharging) {
                        lastBatteryPct = info.percentage
                        lastBatteryCharging = charging
                        pushFast(appContext, force = true)
                    } else if (chargingOverride != null && info.isCharging == chargingOverride) {
                        chargingOverride = null
                    }
                }
                Intent.ACTION_TIME_TICK -> {
                    pushFast(appContext, force = true)
                    scheduleMinuteAlarm(appContext)
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    pushFast(appContext, force = true)
                    scheduleMinuteAlarm(appContext)
                    val now = System.currentTimeMillis()
                    if (now - lastScreenOnRefreshMs > SCREEN_ON_DEBOUNCE_MS) {
                        lastScreenOnRefreshMs = now
                        pushFull(appContext)
                    }
                }
            }
        }

        @Synchronized
        private fun unregisterBatteryMonitor(context: Context) {
            val receiver = batteryMonitor ?: return
            try {
                context.applicationContext.unregisterReceiver(receiver)
            } catch (_: Exception) {
            } finally {
                batteryMonitor = null
            }
        }
    }
}
