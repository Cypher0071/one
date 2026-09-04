package com.rudra.one.widget

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.provideContent
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.rudra.one.widget.data.BatteryHelper
import com.rudra.one.widget.data.CalendarHelper
import com.rudra.one.widget.data.WeatherHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NiagaraGlanceWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val batteryPct = BatteryHelper.getBatteryPercentage(context)
        val agendaItem = CalendarHelper.getNextEvent(context)
        val weatherInfo = WeatherHelper.fetchWeather(context)

        val timeFormat = SimpleDateFormat("h:mm", Locale.getDefault())
        val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
        val now = Date()

        val timeString = timeFormat.format(now)
        val dateString = dateFormat.format(now)

        provideContent {
            GlanceContent(
                timeString = timeString,
                dateString = dateString,
                batteryPct = batteryPct,
                weatherString = "${weatherInfo.conditionIcon} ${weatherInfo.temperature}",
                agendaTitle = agendaItem?.title,
                agendaDetails = agendaItem?.let {
                    val count = if (it.additionalCount > 0) " +${it.additionalCount}" else ""
                    "${it.relativeTime}$count"
                }
            )
        }
    }

    @Composable
    private fun GlanceContent(
        timeString: String,
        dateString: String,
        batteryPct: Int,
        weatherString: String,
        agendaTitle: String?,
        agendaDetails: String?
    ) {
        val white = ColorProvider(androidx.compose.ui.graphics.Color.White)
        val whiteMuted = ColorProvider(androidx.compose.ui.graphics.Color(0xFFE0E0E0))

        val alarmIntent = Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val calendarIntent = Intent(Intent.ACTION_VIEW).apply {
            data = CalendarContract.CONTENT_URI
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val batteryIntent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }

        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalAlignment = Alignment.Start
        ) {
            // Row 1: Time (Clean 52sp bold sans-serif)
            Text(
                text = timeString,
                style = TextStyle(
                    color = white,
                    fontSize = 54.sp,
                    fontWeight = FontWeight.Normal
                ),
                modifier = GlanceModifier.clickable(actionStartActivity(alarmIntent))
            )

            Spacer(modifier = GlanceModifier.height(2.dp))

            // Row 2: Date + Battery + Weather
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = dateString,
                    style = TextStyle(
                        color = whiteMuted,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = GlanceModifier.clickable(actionStartActivity(calendarIntent))
                )

                Spacer(modifier = GlanceModifier.width(10.dp))

                Text(
                    text = "${batteryPct}%",
                    style = TextStyle(
                        color = whiteMuted,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = GlanceModifier.clickable(actionStartActivity(batteryIntent))
                )

                Spacer(modifier = GlanceModifier.width(10.dp))

                Text(
                    text = weatherString,
                    style = TextStyle(
                        color = whiteMuted,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal
                    ),
                    modifier = GlanceModifier.clickable(actionStartActivity(calendarIntent))
                )
            }

            // Row 3: Agenda preview (e.g. Janmashtami · tomorrow +1)
            if (!agendaTitle.isNullOrEmpty() && !agendaDetails.isNullOrEmpty()) {
                Spacer(modifier = GlanceModifier.height(4.dp))
                Row(
                    modifier = GlanceModifier.clickable(actionStartActivity(calendarIntent)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$agendaTitle · $agendaDetails",
                        style = TextStyle(
                            color = whiteMuted,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal
                        )
                    )
                }
            }
        }
    }
}
