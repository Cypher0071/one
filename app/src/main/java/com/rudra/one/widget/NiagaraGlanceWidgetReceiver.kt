package com.rudra.one.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.View
import android.widget.RemoteViews
import com.rudra.one.R
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
import com.rudra.one.widget.data.WeatherInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NiagaraGlanceWidgetReceiver : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        ensureBatteryMonitorRegistered(context)
        updateAllWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        ensureBatteryMonitorRegistered(context)
        // Prime the change cache so the first BATTERY_CHANGED delta is computed correctly.
        val info = BatteryHelper.getBatteryInfo(context.applicationContext)
        lastBatteryPct = info.percentage
        lastBatteryCharging = info.isCharging
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        unregisterBatteryMonitor(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        // NOTE: ACTION_BATTERY_CHANGED / ACTION_SCREEN_ON can never arrive here (they are
        // not manifest-deliverable); they are handled by the runtime monitor registered in
        // ensureBatteryMonitorRegistered(), which forwards to onBatteryMonitorEvent().
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED,
            Intent.ACTION_USER_PRESENT,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_FORCE_UPDATE -> {
                ensureBatteryMonitorRegistered(context)
                refreshAll(context)
            }
        }
    }

    companion object {
        const val ACTION_FORCE_UPDATE = "com.rudra.one.widget.ACTION_FORCE_UPDATE"

        private const val SCREEN_ON_DEBOUNCE_MS = 10_000L

        // Weather is cached briefly so charge-state changes (plug/unplug, 1% steps) push
        // in ~100ms instead of hanging behind a network fetch (up to 8s of timeouts).
        // Previously the bolt stayed visible after unplugging until the slow path finished.
        private const val WEATHER_TTL_MS = 10 * 60 * 1000L
        @Volatile private var lastWeather: WeatherInfo? = null
        @Volatile private var lastWeatherMs: Long = 0L

        @Volatile private var lastBatteryPct: Int = Int.MIN_VALUE
        @Volatile private var lastBatteryCharging: Boolean? = null
        @Volatile private var lastScreenOnRefreshMs: Long = 0L

        @Volatile private var batteryMonitor: BroadcastReceiver? = null

        private fun refreshAll(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val componentName = ComponentName(context, NiagaraGlanceWidgetReceiver::class.java)
            val appWidgetIds = appWidgetManager.getAppWidgetIds(componentName)
            if (appWidgetIds != null && appWidgetIds.isNotEmpty()) {
                updateAllWidgets(context, appWidgetManager, appWidgetIds)
            }
        }

        /**
         * ACTION_BATTERY_CHANGED is sticky and can NEVER be received via the manifest, and
         * ACTION_SCREEN_ON / ACTION_USER_PRESENT are not delivered to manifest receivers on
         * API 26+. Hence the stale-percentage bug: POWER_CONNECTED fires once when the cable
         * is plugged, but nothing wakes the widget as the level climbs 13% -> 14%.
         * This runtime monitor closes that gap. Registration is re-entrant and lazily
         * re-armed from onUpdate/onReceive so it survives process death.
         */
        @Synchronized
        fun ensureBatteryMonitorRegistered(context: Context) {
            if (batteryMonitor != null) return
            val appContext = context.applicationContext
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // Forward to the provider instance path so throttling stays in one place.
                    // Use the application context: the receiver outlives any single callback.
                    this@Companion.onBatteryMonitorEvent(appContext, intent)
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    appContext.registerReceiver(receiver, filter)
                }
                batteryMonitor = receiver
            } catch (_: Exception) {
                // Registration can fail in restricted contexts (e.g. some test harnesses);
                // manifest receivers + periodic updates remain as fallback.
            }
        }

        private fun onBatteryMonitorEvent(appContext: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val info = BatteryHelper.parseBatteryIntent(intent)
                    if (info.percentage != lastBatteryPct || info.isCharging != lastBatteryCharging) {
                        lastBatteryPct = info.percentage
                        lastBatteryCharging = info.isCharging
                        refreshAll(appContext)
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val now = System.currentTimeMillis()
                    if (now - lastScreenOnRefreshMs > SCREEN_ON_DEBOUNCE_MS) {
                        lastScreenOnRefreshMs = now
                        refreshAll(appContext)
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
                // Already unregistered or process shutting down; safe to ignore.
            } finally {
                batteryMonitor = null
            }
        }

        fun updateAllWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(context),
            appWidgetIds: IntArray? = null
        ) {
            val ids = appWidgetIds ?: run {
                val componentName = ComponentName(context, NiagaraGlanceWidgetReceiver::class.java)
                appWidgetManager.getAppWidgetIds(componentName)
            }
            if (ids == null || ids.isEmpty()) return

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val batteryInfo = BatteryHelper.getBatteryInfo(context)
                    // Sync the push-path cache so a poll doesn't re-trigger a battery update.
                    lastBatteryPct = batteryInfo.percentage
                    lastBatteryCharging = batteryInfo.isCharging

                    val agendaItem = CalendarHelper.getNextEvent(context)
                    val nowMs = System.currentTimeMillis()
                    val weatherInfo = run {
                        val cached = lastWeather
                        if (cached != null && nowMs - lastWeatherMs < WEATHER_TTL_MS) {
                            cached
                        } else {
                            WeatherHelper.fetchWeather(context).also {
                                lastWeather = it
                                lastWeatherMs = nowMs
                            }
                        }
                    }

                    val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
                    val dateString = dateFormat.format(Date())

                    for (widgetId in ids) {
                        val views = RemoteViews(context.packageName, R.layout.widget_niagara_glance)

                        // 1. Date
                        views.setTextViewText(R.id.glance_date, dateString)

                        // 2. Battery (Percentage + Charging bolt)
                        views.setTextViewText(R.id.glance_battery_pct, "${batteryInfo.percentage}%")
                        views.setViewVisibility(
                            R.id.glance_battery_bolt,
                            if (batteryInfo.isCharging) View.VISIBLE else View.GONE
                        )

                        // 3. Weather
                        views.setImageViewResource(R.id.glance_weather_icon, weatherInfo.iconRes)
                        views.setTextViewText(R.id.glance_weather_temp, weatherInfo.temperature)

                        // 4. Agenda Preview
                        if (agendaItem != null && agendaItem.title.isNotEmpty() && agendaItem.relativeTime.isNotEmpty()) {
                            val countStr = if (agendaItem.additionalCount > 0) " +${agendaItem.additionalCount}" else ""
                            views.setTextViewText(
                                R.id.glance_agenda,
                                "${agendaItem.title} · ${agendaItem.relativeTime}$countStr"
                            )
                            views.setViewVisibility(R.id.glance_agenda, View.VISIBLE)
                        } else {
                            views.setViewVisibility(R.id.glance_agenda, View.GONE)
                        }

                        // Pending Intents
                        // Alarm intent for clock
                        val alarmIntent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        val alarmPending = PendingIntent.getActivity(
                            context,
                            1001,
                            alarmIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        views.setOnClickPendingIntent(R.id.glance_clock, alarmPending)

                        // Calendar intent for date & agenda
                        val calendarIntent = Intent(Intent.ACTION_VIEW).apply {
                            data = CalendarContract.CONTENT_URI
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        val calendarPending = PendingIntent.getActivity(
                            context,
                            1002,
                            calendarIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        views.setOnClickPendingIntent(R.id.glance_date, calendarPending)
                        views.setOnClickPendingIntent(R.id.glance_agenda, calendarPending)
                        views.setOnClickPendingIntent(R.id.glance_weather_container, calendarPending)

                        // Battery usage summary intent
                        val batteryIntent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        val batteryPending = PendingIntent.getActivity(
                            context,
                            1003,
                            batteryIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        views.setOnClickPendingIntent(R.id.glance_battery_container, batteryPending)

                        appWidgetManager.updateAppWidget(widgetId, views)
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }
}
