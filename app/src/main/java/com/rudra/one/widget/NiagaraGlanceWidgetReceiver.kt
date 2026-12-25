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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bounds a BroadcastReceiver goAsync() wait below Android's 10s ANR limit and
 * ensures finish() runs at most once even if completion and timeout race.
 */
internal class PendingResultGuard(
    private val finishAction: () -> Unit,
    timeoutMs: Long,
    scheduleTimeout: (Runnable, Long) -> Unit,
    private val cancelTimeout: (Runnable) -> Unit
) {
    private val finished = AtomicBoolean(false)
    private val timeoutRunnable = Runnable { finish() }

    init {
        scheduleTimeout(timeoutRunnable, timeoutMs)
    }

    fun finish() {
        if (finished.compareAndSet(false, true)) {
            cancelTimeout(timeoutRunnable)
            try {
                finishAction()
            } catch (_: Exception) {
            }
        }
    }
}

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
            ACTION_FORCE_UPDATE -> {
                // Exported receiver: anyone can send this. Ignore bursts; the real
                // minute alarm is >= 60s apart.
                val now = android.os.SystemClock.elapsedRealtime()
                if (lastForceUpdateAt != 0L && now - lastForceUpdateAt < FORCE_UPDATE_DEBOUNCE_MS) {
                    // Burst: skip the network refresh, but still repaint and re-arm so a
                    // debounced REAL tick (e.g. overdue alarm + on-time alarm) never
                    // breaks the minute chain.
                    scheduleMinuteAlarm(context)
                    // force=false: a spoofed burst renders nothing unless the content
                    // changed; a real overdue tick still repaints (minute changed).
                    pushFast(context, force = false)
                    super.onReceive(context, intent)
                    return
                }
                lastForceUpdateAt = now
                val app = context.applicationContext
                val guard = createPendingResultGuard(goAsync())
                ioScope.launch {
                    try {
                        val pm = app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        val wl = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "one:MinuteAlarmWakeLock")
                        try {
                            wl?.acquire(2000L)
                            scheduleMinuteAlarm(app)
                            pushFast(app, force = true)
                            NiagaraGlanceService.startIfWidgetsExist(app)
                            if (!GlanceCache.weatherFresh() || GlanceCache.shouldRefreshCalendar(System.currentTimeMillis())) {
                                pushFull(app)
                            }
                        } finally {
                            try {
                                if (wl?.isHeld == true) wl.release()
                            } catch (_: Exception) {
                            }
                        }
                    } finally {
                        guard.finish()
                    }
                }
            }
            Intent.ACTION_PROVIDER_CHANGED -> {
                scheduleMinuteAlarm(context)
                pushFast(context, force = true)
                NiagaraGlanceService.startIfWidgetsExist(context)
                // Calendar sync bursts must never block on GPS or Open-Meteo.
                val guard = createPendingResultGuard(goAsync())
                refreshCalendarAsync(context, guard)
            }
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_LOCALE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                scheduleMinuteAlarm(context)
                pushFast(context, force = true)
                NiagaraGlanceService.startIfWidgetsExist(context)
                val guard = createPendingResultGuard(goAsync())
                pushFull(context, guard)
            }
        }
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_FORCE_UPDATE = "com.rudra.one.widget.ACTION_FORCE_UPDATE"
        private const val TAG = "NiagaraGlanceReceiver"

        private const val SCREEN_ON_DEBOUNCE_MS = 10_000L
        private const val MINUTE_ALARM_REQUEST = 4401
        private const val FORCE_UPDATE_DEBOUNCE_MS = 5_000L
        private const val GO_ASYNC_TIMEOUT_MS = 6_000L

        private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val mainHandler = Handler(Looper.getMainLooper())
        private val pushFastLock = Any()

        @Volatile private var lastSnapshot: GlanceSnapshot? = null
        @Volatile private var lastBatteryPct: Int = Int.MIN_VALUE
        @Volatile private var lastBatteryCharging: Boolean? = null
        @Volatile private var lastScreenOnRefreshMs: Long = 0L
        @Volatile private var chargingOverride: Boolean? = null
        @Volatile private var batteryMonitor: BroadcastReceiver? = null
        @Volatile private var retryGeneration: Int = 0
        @Volatile private var lastForceUpdateAt: Long = 0L

        // pushFull coalescing (see pushFull). Guarded by fullLock.
        private val fullLock = Any()
        private var fullJob: Job? = null
        private var fullRerun = false
        private val fullPendingResults = mutableListOf<PendingResultGuard>()

        private fun createPendingResultGuard(
            pendingResult: BroadcastReceiver.PendingResult,
            timeoutMs: Long = GO_ASYNC_TIMEOUT_MS
        ): PendingResultGuard = PendingResultGuard(
            finishAction = { pendingResult.finish() },
            timeoutMs = timeoutMs,
            scheduleTimeout = { runnable, delayMs -> mainHandler.postDelayed(runnable, delayMs) },
            cancelTimeout = { runnable -> mainHandler.removeCallbacks(runnable) }
        )

        fun ensureMonitor(context: Context) = ensureBatteryMonitorRegistered(context)

        /**
         * Paints clock/date/battery/bolt/cached weather/agenda on the calling thread.
         * Never hits the network. This is what makes plug/unplug and 1% steps match Niagara.
         */
        @JvmStatic
        fun pushFast(context: Context, force: Boolean = false) {
            val app = context.applicationContext
            ensureBatteryMonitorRegistered(app)
            synchronized(pushFastLock) {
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

        /**
         * Network/provider refresh. Overlapping triggers are coalesced, never
         * cancelled: cancelling restarted the up-to-10s location wait on every
         * screen-on/plug event, so in a burst the weather could never finish.
         * A trigger arriving mid-run schedules exactly one more pass.
         */
        private fun pushFull(context: Context, pendingGuard: PendingResultGuard? = null) {
            val app = context.applicationContext
            ensureBatteryMonitorRegistered(app)
            synchronized(fullLock) {
                pendingGuard?.let { fullPendingResults += it }
                if (fullJob?.isActive == true) {
                    fullRerun = true
                    return
                }
                fullJob = ioScope.launch { runFullPasses(app) }
            }
        }

        private suspend fun runFullPasses(app: Context) {
            while (true) {
                // Results queued before this pass are finished by it, so a goAsync()
                // broadcast waits at most ~one pass (and is further capped by PendingResultGuard).
                val owned = synchronized(fullLock) {
                    fullRerun = false
                    fullPendingResults.toList().also { fullPendingResults.clear() }
                }
                try {
                    if (!GlanceCache.weatherFresh()) {
                        GlanceCache.markWeatherAttempt()
                        // null = unknown: keep showing the last real reading.
                        WeatherHelper.fetchWeather(app)?.let { GlanceCache.putWeather(app, it) }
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
                } catch (e: Exception) {
                    Log.w(TAG, "pushFull failed", e)
                } finally {
                    mainHandler.post { pushFast(app, force = true) }
                    for (guard in owned) {
                        guard.finish()
                    }
                }
                val again = synchronized(fullLock) {
                    if (fullRerun) true else {
                        fullJob = null
                        false
                    }
                }
                if (!again) return
            }
        }

        /**
         * Network/provider pass only if weather or calendar is stale, at most once per
         * [SCREEN_ON_DEBOUNCE_MS]. Called on screen-on by the fallback monitor and by the
         * glance service (screen-on + its minute ticker), whichever one is active.
         */
        fun refreshIfStale(context: Context) {
            // Debounce on the monotonic clock: a wall-clock change (time set back) must
            // not block refreshes until the clock catches up again.
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            if (lastScreenOnRefreshMs != 0L && nowElapsed - lastScreenOnRefreshMs <= SCREEN_ON_DEBOUNCE_MS) return
            val now = System.currentTimeMillis()
            if (GlanceCache.weatherFresh(now) && !GlanceCache.shouldRefreshCalendar(now)) return
            lastScreenOnRefreshMs = nowElapsed
            pushFull(context)
        }

        /** Fetch weather now, ignoring the failure back-off (location just granted). */
        fun refreshWeatherNow(context: Context) {
            GlanceCache.resetWeatherBackoff()
            updateAllWidgets(context)
        }

        fun refreshCalendar(context: Context) = refreshCalendarAsync(context, null)

        private fun refreshCalendarAsync(context: Context, pendingGuard: PendingResultGuard?) {
            val app = context.applicationContext
            if (!CalendarHelper.hasPermission(app)) {
                pendingGuard?.finish()
                return
            }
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
                } finally {
                    pendingGuard?.finish()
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
            // RTC (not RTC_WAKEUP): nobody sees the widget with the screen off, so the
            // tick must not wake the CPU 1440x/day. A missed tick is delivered as soon
            // as the device wakes, and SCREEN_ON repaints immediately anyway.
            try {
                am.setExact(AlarmManager.RTC, next, pi)
            } catch (_: SecurityException) {
                try {
                    am.set(AlarmManager.RTC, next, pi)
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
         * ACTION_BATTERY_CHANGED / SCREEN_ON / USER_PRESENT / TIME_TICK / POWER_* are not
         * delivered to manifest receivers (Android 8+ implicit-broadcast limits). This
         * runtime receiver covers them while the process is alive and the glance service
         * is not running; the service owns its own receiver and unregisters this one
         * ([releaseMonitorForService]) so every event is handled exactly once.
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
                    refreshIfStale(appContext)
                }
            }
        }

        /** Called by the glance service when it takes over event handling. */
        fun releaseMonitorForService(context: Context) = unregisterBatteryMonitor(context)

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
