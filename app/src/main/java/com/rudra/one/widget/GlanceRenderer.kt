package com.rudra.one.widget

import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.DrawableRes
import androidx.annotation.FontRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import com.rudra.one.R
import com.rudra.one.widget.data.AgendaItem
import com.rudra.one.widget.data.WeatherInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

/**
 * Builds the glance RemoteViews. Text is drawn to bitmaps with Josefin Sans in
 * *this* process — the widget host silently drops android:fontFamily.
 *
 * Niagara Neo (Peter Huber, Niagara design update): Josefin Sans is the
 * geometric face (clock + glance row). Clock = Light; row/agenda = Medium.
 */
internal data class GlanceSnapshot(
    val time: String,
    val date: String,
    val batteryPct: Int,
    val isCharging: Boolean,
    val weather: WeatherInfo,
    val agenda: AgendaItem?
)

internal object GlanceRenderer {
    private const val CLOCK_SP = 50f
    private const val CLOCK_TRACKING = 0.04f
    private const val ROW_SP = 16f
    private const val ICON_DP = 16
    private const val BOLT_W_DP = 11f
    private const val BOLT_H_DP = 16.34f
    private const val TEXT_COLOR = 0xFFFFFFFF.toInt()

    @Volatile private var clockFace: Typeface? = null
    @Volatile private var rowFace: Typeface? = null

    @Volatile private var cachedDateText: String? = null
    @Volatile private var cachedDateBmp: Bitmap? = null

    @Volatile private var cachedBatteryText: String? = null
    @Volatile private var cachedBatteryBmp: Bitmap? = null

    @Volatile private var cachedWeatherText: String? = null
    @Volatile private var cachedWeatherBmp: Bitmap? = null

    @Volatile private var cachedWeatherIconRes: Int = 0
    @Volatile private var cachedWeatherIconBmp: Bitmap? = null

    @Volatile private var cachedBoltBmp: Bitmap? = null

    @Volatile private var cachedAgendaText: String? = null
    @Volatile private var cachedAgendaBmp: Bitmap? = null

    @Volatile private var preRenderedTime: String? = null
    @Volatile private var preRenderedClockBmp: Bitmap? = null

    fun preRenderNextMinute(context: Context, nextMs: Long) {
        val roundedMs = ((nextMs + 500L) / 1000L) * 1000L
        val now = Date(roundedMs)
        val timePattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        val timeStr = SimpleDateFormat(timePattern, Locale.getDefault()).format(now)
        if (preRenderedTime == timeStr && preRenderedClockBmp != null) return
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
        val bmp = renderText(context, timeStr, CLOCK_SP, clockTf, CLOCK_TRACKING)
        preRenderedTime = timeStr
        preRenderedClockBmp = bmp
    }

    fun snapshot(
        context: Context,
        batteryPct: Int,
        isCharging: Boolean,
        weather: WeatherInfo,
        agenda: AgendaItem?,
        nowMs: Long = System.currentTimeMillis()
    ): GlanceSnapshot {
        // Round to nearest second to guard against sub-second AlarmManager timer jitter
        // (e.g. alarm firing at :59.980 displaying previous minute)
        val roundedMs = ((nowMs + 500L) / 1000L) * 1000L
        val now = Date(roundedMs)
        val timePattern = if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
        return GlanceSnapshot(
            time = SimpleDateFormat(timePattern, Locale.getDefault()).format(now),
            date = SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(now),
            batteryPct = batteryPct,
            isCharging = isCharging,
            weather = weather,
            agenda = agenda
        )
    }

    fun build(context: Context, snap: GlanceSnapshot): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.widget_niagara_glance)
        val clockTf = face(context, R.font.josefin_sans_light, { clockFace }) { clockFace = it }
        val rowTf = face(context, R.font.josefin_sans_medium, { rowFace }) { rowFace = it }

        val clockBmp = if (preRenderedTime == snap.time && preRenderedClockBmp != null) {
            preRenderedClockBmp!!
        } else {
            val bmp = renderText(context, snap.time, CLOCK_SP, clockTf, CLOCK_TRACKING)
            preRenderedTime = snap.time
            preRenderedClockBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_clock, clockBmp)

        val dateBmp = if (cachedDateText == snap.date && cachedDateBmp != null) {
            cachedDateBmp!!
        } else {
            val bmp = renderText(context, snap.date, ROW_SP, rowTf)
            cachedDateText = snap.date
            cachedDateBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_date, dateBmp)

        val batteryText = "${snap.batteryPct}%"
        val batteryBmp = if (cachedBatteryText == batteryText && cachedBatteryBmp != null) {
            cachedBatteryBmp!!
        } else {
            val bmp = renderText(context, batteryText, ROW_SP, rowTf)
            cachedBatteryText = batteryText
            cachedBatteryBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_battery_pct, batteryBmp)

        val tempText = snap.weather.temperature
        val tempBmp = if (cachedWeatherText == tempText && cachedWeatherBmp != null) {
            cachedWeatherBmp!!
        } else {
            val bmp = renderText(context, tempText, ROW_SP, rowTf)
            cachedWeatherText = tempText
            cachedWeatherBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_weather_temp, tempBmp)

        val iconRes = snap.weather.iconRes
        val iconBmp = if (cachedWeatherIconRes == iconRes && cachedWeatherIconBmp != null) {
            cachedWeatherIconBmp!!
        } else {
            val bmp = drawableBitmap(context, iconRes, ICON_DP.toFloat(), ICON_DP.toFloat())
            cachedWeatherIconRes = iconRes
            cachedWeatherIconBmp = bmp
            bmp
        }
        views.setImageViewBitmap(R.id.glance_weather_icon, iconBmp)

        if (snap.isCharging) {
            val boltBmp = cachedBoltBmp ?: drawableBitmap(context, R.drawable.ic_glance_charging, BOLT_W_DP, BOLT_H_DP).also {
                cachedBoltBmp = it
            }
            views.setImageViewBitmap(R.id.glance_battery_bolt, boltBmp)
            views.setViewVisibility(R.id.glance_battery_bolt, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_battery_bolt, View.GONE)
        }

        val agenda = snap.agenda
        if (agenda != null && agenda.title.isNotEmpty() && agenda.relativeTime.isNotEmpty()) {
            val extra = if (agenda.additionalCount > 0) " +${agenda.additionalCount}" else ""
            val agendaText = "${agenda.title} · ${agenda.relativeTime}$extra"
            val agendaBmp = if (cachedAgendaText == agendaText && cachedAgendaBmp != null) {
                cachedAgendaBmp!!
            } else {
                val bmp = renderText(context, agendaText, ROW_SP, rowTf)
                cachedAgendaText = agendaText
                cachedAgendaBmp = bmp
                bmp
            }
            views.setImageViewBitmap(R.id.glance_agenda, agendaBmp)
            views.setViewVisibility(R.id.glance_agenda, View.VISIBLE)
        } else {
            views.setViewVisibility(R.id.glance_agenda, View.GONE)
        }

        bindClicks(context, views)
        return views
    }

    private fun bindClicks(context: Context, views: RemoteViews) {
        val alarm = PendingIntent.getActivity(
            context,
            1001,
            IntentAlarm(),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.glance_clock, alarm)

        val calendar = PendingIntent.getActivity(
            context,
            1002,
            android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                data = CalendarContract.CONTENT_URI
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.glance_date, calendar)
        views.setOnClickPendingIntent(R.id.glance_agenda, calendar)
        views.setOnClickPendingIntent(R.id.glance_weather_container, calendar)

        val battery = PendingIntent.getActivity(
            context,
            1003,
            android.content.Intent(android.content.Intent.ACTION_POWER_USAGE_SUMMARY).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        views.setOnClickPendingIntent(R.id.glance_battery_container, battery)
    }

    private fun IntentAlarm(): android.content.Intent =
        android.content.Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK
        }

    fun preloadFonts(context: Context) {
        val app = context.applicationContext
        if (clockFace == null) {
            loadFont(app, R.font.josefin_sans_light)?.let { clockFace = it }
        }
        if (rowFace == null) {
            loadFont(app, R.font.josefin_sans_medium)?.let { rowFace = it }
        }
    }

    private fun loadFont(context: Context, @FontRes id: Int): Typeface? {
        return try {
            ResourcesCompat.getFont(context, id)
        } catch (_: Exception) {
            null
        }
    }

    private fun face(
        context: Context,
        @FontRes id: Int,
        cached: () -> Typeface?,
        onLoaded: (Typeface) -> Unit
    ): Typeface {
        cached()?.let { return it }
        val loaded = loadFont(context, id)
        if (loaded != null) {
            onLoaded(loaded)
            return loaded
        }
        // Do NOT cache fallback Typeface.SANS_SERIF so future renders retry loading the custom font
        return Typeface.SANS_SERIF
    }

    private fun renderText(
        context: Context,
        text: String,
        sp: Float,
        typeface: Typeface,
        tracking: Float = 0f
    ): Bitmap {
        val px = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            sp,
            context.resources.displayMetrics
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            this.typeface = typeface
            this.color = TEXT_COLOR
            this.textSize = px
            this.letterSpacing = tracking
            this.isFilterBitmap = true
            this.isDither = true
        }
        val fm = paint.fontMetrics
        val width = ceil(paint.measureText(text)).toInt().coerceAtLeast(1)
        val height = ceil(fm.descent - fm.ascent).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(text, 0f, -fm.ascent, paint)
        return bmp
    }

    private fun drawableBitmap(
        context: Context,
        @DrawableRes res: Int,
        widthDp: Float,
        heightDp: Float
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val w = (widthDp * density).toInt().coerceAtLeast(1)
        val h = (heightDp * density).toInt().coerceAtLeast(1)
        if (res == 0) {
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val drawable = try {
            ContextCompat.getDrawable(context, res)?.mutate()
        } catch (_: Exception) {
            null
        } ?: return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return drawable.toBitmap(w, h, Bitmap.Config.ARGB_8888)
    }
}
