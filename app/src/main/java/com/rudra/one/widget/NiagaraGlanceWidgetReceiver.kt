package com.rudra.one.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.View
import android.widget.RemoteViews
import com.rudra.one.R
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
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
        updateAllWidgets(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        when (action) {
            Intent.ACTION_POWER_CONNECTED,
            Intent.ACTION_POWER_DISCONNECTED,
            Intent.ACTION_USER_PRESENT,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_FORCE_UPDATE -> {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val componentName = ComponentName(context, NiagaraGlanceWidgetReceiver::class.java)
                val appWidgetIds = appWidgetManager.getAppWidgetIds(componentName)
                if (appWidgetIds != null && appWidgetIds.isNotEmpty()) {
                    updateAllWidgets(context, appWidgetManager, appWidgetIds)
                }
            }
        }
    }

    companion object {
        const val ACTION_FORCE_UPDATE = "com.rudra.one.widget.ACTION_FORCE_UPDATE"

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
                    val agendaItem = CalendarHelper.getNextEvent(context)
                    val weatherInfo = WeatherHelper.fetchWeather(context)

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
